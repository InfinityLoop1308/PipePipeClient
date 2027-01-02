package org.schabi.newpipe.settings

import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.streams.io.SharpInputStream
import org.schabi.newpipe.streams.io.SharpOutputStream
import org.schabi.newpipe.streams.io.StoredFileHelper
import org.schabi.newpipe.util.ZipHelper
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.io.ObjectOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipOutputStream

class ContentSettingsManager(private val fileLocator: NewPipeFileLocator) {
    companion object {
        const val TAG = "ContentSetManager"
        private const val SQLITE_HEADER_MIN_BYTES = 100L
        private val SQLITE_MAGIC_BYTES =
            "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
        private val VIRTUAL_TABLE_REGEX = Regex("""(?i)\bCREATE\s+VIRTUAL\s+TABLE\b""")

        internal val EXCLUDED_RESTORE_KEYS = setOf(
            "debug_sync_server",
            "cast_receiver_enabled",
            "cast_receiver_tokens",
            "cast_controller_tokens"
        )

        internal fun isExcludedExportKey(key: String): Boolean {
            return key.endsWith("_cookies_key") ||
                key == "proxy_token_key" ||
                key == "cast_receiver_tokens" ||
                key == "cast_controller_tokens"
        }

        internal fun sanitizePreferencesForExport(entries: Map<String, *>): HashMap<String, Any?> {
            val sanitized = HashMap<String, Any?>()
            for ((key, value) in entries) {
                if (!isExcludedExportKey(key)) {
                    sanitized[key] = value
                }
            }
            return sanitized
        }

        @Throws(IOException::class)
        internal fun validateSqliteMagic(file: File) {
            if (!file.isFile || file.length() < SQLITE_HEADER_MIN_BYTES) {
                throw IOException("Backup database is missing or smaller than SQLite header")
            }
            val header = ByteArray(SQLITE_MAGIC_BYTES.size)
            FileInputStream(file).use { input ->
                var offset = 0
                while (offset < header.size) {
                    val read = input.read(header, offset, header.size - offset)
                    if (read <= 0) {
                        throw IOException("Unexpected EOF reading SQLite header")
                    }
                    offset += read
                }
            }
            if (!header.contentEquals(SQLITE_MAGIC_BYTES)) {
                throw IOException("Backup database has invalid SQLite magic header")
            }
        }

        @Throws(IOException::class)
        internal fun validateSchemaEntry(type: String?, name: String?, sql: String?) {
            val normalizedType = type?.trim()?.lowercase(Locale.ROOT) ?: ""
            when (normalizedType) {
                "trigger" -> throw IOException(
                    "Backup database contains forbidden trigger: ${name ?: "<unnamed>"}"
                )
                "view" -> throw IOException(
                    "Backup database contains forbidden view: ${name ?: "<unnamed>"}"
                )
                "table", "index" -> {
                    if (sql != null && VIRTUAL_TABLE_REGEX.containsMatchIn(sql)) {
                        throw IOException(
                            "Backup database contains forbidden virtual table: ${name ?: "<unnamed>"}"
                        )
                    }
                }
                else -> throw IOException(
                    "Backup database contains unsupported schema object type: $normalizedType"
                )
            }
        }
    }

    /**
     * Exports given [SharedPreferences] to the file in given outputPath.
     * It also creates the file.
     */
    @Throws(Exception::class)
    fun exportDatabase(preferences: SharedPreferences, file: StoredFileHelper) {
        val exportable = sanitizePreferencesForExport(preferences.all)
        file.create()
        ZipOutputStream(BufferedOutputStream(SharpOutputStream(file.stream)))
            .use { outZip ->
                ZipHelper.addFileToZip(outZip, fileLocator.db.path, "newpipe.db")

                try {
                    ObjectOutputStream(FileOutputStream(fileLocator.settings)).use { output ->
                        output.writeObject(exportable)
                        output.flush()
                    }
                } catch (e: IOException) {
                    Log.e(TAG, "Unable to exportDatabase", e)
                }

                // legacy format, kept so that older versions and NewPipe can still read it
                ZipHelper.addFileToZip(outZip, fileLocator.settings.path, "newpipe.settings")

                writePreferencesJson(exportable, FileOutputStream(fileLocator.settingsJson))
                ZipHelper.addFileToZip(outZip, fileLocator.settingsJson.path, "preferences.json")
            }
    }

    /** Exports only the given [SharedPreferences], as JSON (same as `preferences.json` in the full backup). */
    @Throws(Exception::class)
    fun exportSettingsOnly(preferences: SharedPreferences, file: StoredFileHelper) {
        file.create()
        writePreferencesJson(sanitizePreferencesForExport(preferences.all), SharpOutputStream(file.stream))
    }

    /** Replaces all preferences by the ones read from the JSON [file]. Throws if the file is not valid. */
    @Throws(Exception::class)
    fun importSettingsOnly(preferences: SharedPreferences, file: StoredFileHelper) {
        SharpInputStream(file.stream).use { applyJson(preferences, it) }
    }

    fun resetSettings(preferences: SharedPreferences) {
        preferences.edit().clear().commit()
    }

    fun deleteSettingsFile() {
        fileLocator.settings.delete()
        fileLocator.settingsJson.delete()
    }

    /**
     * Tries to create database directory if it does not exist.
     *
     * @return Whether the directory exists afterwards.
     */
    fun ensureDbDirectoryExists(): Boolean {
        return fileLocator.dbDir.exists() || fileLocator.dbDir.mkdir()
    }

    private fun deleteTmpDbFiles() {
        fileLocator.dbTmp.delete()
        fileLocator.dbTmpJournal.delete()
        fileLocator.dbTmpWal.delete()
        fileLocator.dbTmpShm.delete()
    }

    @Throws(IOException::class)
    private fun validateSqliteDatabase(tmpFile: File) {
        validateSqliteMagic(tmpFile)
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(
                tmpFile.path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            db.rawQuery("PRAGMA trusted_schema = OFF", null).use { it.moveToFirst() }
            db.rawQuery("SELECT type, name, sql FROM sqlite_master", null).use { cursor ->
                while (cursor.moveToNext()) {
                    validateSchemaEntry(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getString(2)
                    )
                }
            }
            db.rawQuery("PRAGMA quick_check(1)", null).use { cursor ->
                val result = if (cursor.moveToFirst()) cursor.getString(0) else null
                if (!"ok".equals(result, ignoreCase = true)) {
                    throw IOException("Backup database failed integrity check: ${result ?: "empty"}")
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Invalid SQLite backup database", e)
        } finally {
            runCatching { db?.close() }
            fileLocator.dbTmpJournal.delete()
            fileLocator.dbTmpWal.delete()
            fileLocator.dbTmpShm.delete()
        }
    }

    @Throws(IOException::class)
    private fun atomicSwapDb(tmpFile: File, targetFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                return
            } catch (ignored: IOException) {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                return
            }
        }
        if (!tmpFile.renameTo(targetFile)) {
            throw IOException("Failed to move validated database into place")
        }
    }

    @Throws(Exception::class)
    fun extractDb(file: StoredFileHelper): Boolean {
        deleteTmpDbFiles()
        val extracted = ZipHelper.extractFileFromZip(file, fileLocator.dbTmp.path, "newpipe.db")
        if (!extracted) {
            deleteTmpDbFiles()
            return false
        }

        try {
            validateSqliteDatabase(fileLocator.dbTmp)
            NewPipeDatabase.close()
            fileLocator.dbJournal.delete()
            fileLocator.dbWal.delete()
            fileLocator.dbShm.delete()
            atomicSwapDb(fileLocator.dbTmp, fileLocator.db)
        } catch (e: Exception) {
            deleteTmpDbFiles()
            throw e
        }

        return true
    }

    /** Extracts the settings from the backup, preferring the JSON ones over the legacy ones. */
    fun extractSettings(file: StoredFileHelper): Boolean {
        fileLocator.settings.delete()
        fileLocator.settingsJson.delete()
        val hasJson = ZipHelper.extractFileFromZip(
            file, fileLocator.settingsJson.path, "preferences.json"
        )
        return hasJson ||
            ZipHelper.extractFileFromZip(file, fileLocator.settings.path, "newpipe.settings")
    }

    fun loadSharedPreferences(preferences: SharedPreferences) {
        try {
            if (fileLocator.settingsJson.exists()) {
                FileInputStream(fileLocator.settingsJson).use { applyJson(preferences, it) }
            } else {
                FileInputStream(fileLocator.settings).use { applyLegacy(preferences, it) }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to loadSharedPreferences", e)
        }
    }

    private fun writePreferencesJson(entries: Map<String, *>, out: OutputStream) {
        out.buffered().use {
            JsonWriter.indent("").on(it).`object`(entries).done()
        }
    }

    private fun applyJson(preferences: SharedPreferences, stream: InputStream) {
        val json = JsonParser.`object`().from(stream)
        val editor = preferences.edit()
        editor.clear()
        for ((key, value) in json) {
            if (key in EXCLUDED_RESTORE_KEYS) continue
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Double -> editor.putFloat(key, value.toFloat())
                is String -> editor.putString(key, value)
                is JsonArray -> editor.putStringSet(
                    key, value.mapNotNull { it as? String }.toSet()
                )
            }
        }
        if (!editor.commit()) {
            throw IOException("Unable to commit preferences")
        }
    }

    /** Only for the `newpipe.settings` entry of old backups. */
    @Throws(IOException::class, ClassNotFoundException::class)
    private fun applyLegacy(preferences: SharedPreferences, stream: InputStream) {
        PreferencesObjectInputStream(stream).use { input ->
            @Suppress("UNCHECKED_CAST")
            val entries = input.readObject() as Map<String, *>
            val editor = preferences.edit()
            editor.clear()
            for ((key, value) in entries) {
                if (key in EXCLUDED_RESTORE_KEYS) continue
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is String -> editor.putString(key, value)
                    // There are currently only Sets with type String possible
                    is Set<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        editor.putStringSet(key, value as Set<String>?)
                    }
                }
            }
            editor.commit()
        }
    }
}
