package org.schabi.newpipe.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.ObjectOutputStream
import java.io.Serializable
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets

class BackupAndPreferencesSecurityTest {

    @Test
    fun preferencesObjectInputStreamAllowsHashMapAndRejectsProxiesAndNonWhitelistedClasses() {
        val allowed = HashMap<String, Any>()
        allowed["flag"] = true
        allowed["count"] = 42
        allowed["tags"] = HashSet(listOf("a", "b"))

        val allowedBytes = ByteArrayOutputStream().use { baos ->
            ObjectOutputStream(baos).use { it.writeObject(allowed) }
            baos.toByteArray()
        }
        val restored = PreferencesObjectInputStream(ByteArrayInputStream(allowedBytes)).use {
            it.readObject()
        }
        assertEquals(allowed, restored)

        // Dynamic Proxy deserialization must fail closed via resolveProxyClass
        val handler = SerializableInvocationHandler()
        val proxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Runnable::class.java),
            handler,
        )
        val proxyBytes = ByteArrayOutputStream().use { baos ->
            ObjectOutputStream(baos).use { it.writeObject(proxy) }
            baos.toByteArray()
        }
        assertThrows(ClassNotFoundException::class.java) {
            PreferencesObjectInputStream(ByteArrayInputStream(proxyBytes)).use { it.readObject() }
        }

        // Non-whitelisted concrete class must fail closed via resolveClass
        val forbiddenBytes = ByteArrayOutputStream().use { baos ->
            ObjectOutputStream(baos).use { it.writeObject(File("/tmp/test")) }
            baos.toByteArray()
        }
        assertThrows(ClassNotFoundException::class.java) {
            PreferencesObjectInputStream(ByteArrayInputStream(forbiddenBytes)).use { it.readObject() }
        }
    }

    @Test
    fun excludedRestoreKeysAndExportSanitizationProtectSensitiveTokensAndCookies() {
        assertTrue("debug_sync_server" in ContentSettingsManager.EXCLUDED_RESTORE_KEYS)
        assertTrue("cast_receiver_enabled" in ContentSettingsManager.EXCLUDED_RESTORE_KEYS)
        assertTrue("cast_receiver_tokens" in ContentSettingsManager.EXCLUDED_RESTORE_KEYS)
        assertTrue("cast_controller_tokens" in ContentSettingsManager.EXCLUDED_RESTORE_KEYS)

        val raw = mapOf(
            "theme_key" to "dark_theme",
            "youtube_cookies_key" to "SID=secret",
            "bilibili_cookies_key" to "SESSDATA=secret",
            "niconico_cookies_key" to "user_session=secret",
            "recaptcha_cookies_key" to "rc=secret",
            "proxy_token_key" to "tok_secret",
            "cast_receiver_tokens" to setOf("tok1"),
            "cast_controller_tokens" to """{"dev":"tok2"}""",
            "seek_duration_key" to "10000",
        )
        val sanitized = ContentSettingsManager.sanitizePreferencesForExport(raw)
        assertEquals(HashMap::class.java, sanitized.javaClass)
        assertEquals("dark_theme", sanitized["theme_key"])
        assertEquals("10000", sanitized["seek_duration_key"])
        assertFalse(sanitized.containsKey("youtube_cookies_key"))
        assertFalse(sanitized.containsKey("bilibili_cookies_key"))
        assertFalse(sanitized.containsKey("niconico_cookies_key"))
        assertFalse(sanitized.containsKey("recaptcha_cookies_key"))
        assertFalse(sanitized.containsKey("proxy_token_key"))
        assertFalse(sanitized.containsKey("cast_receiver_tokens"))
        assertFalse(sanitized.containsKey("cast_controller_tokens"))

        // Verify sanitized map round-trips cleanly through PreferencesObjectInputStream
        val serialized = ByteArrayOutputStream().use { baos ->
            ObjectOutputStream(baos).use { it.writeObject(sanitized) }
            baos.toByteArray()
        }
        val deserialized = PreferencesObjectInputStream(ByteArrayInputStream(serialized)).use {
            it.readObject()
        }
        assertEquals(sanitized, deserialized)
    }

    @Test
    fun sqliteMagicAndSchemaValidationFailClosedOnTriggersViewsVirtualTablesAndBadHeaders() {
        val validDb = File.createTempFile("valid_sqlite_", ".db")
        val shortFile = File.createTempFile("short_sqlite_", ".db")
        val badMagic = File.createTempFile("bad_magic_", ".db")
        try {
            val header = ByteArray(100)
            val magic = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)
            System.arraycopy(magic, 0, header, 0, magic.size)
            validDb.writeBytes(header)
            shortFile.writeBytes(magic) // < 100 bytes
            badMagic.writeBytes(ByteArray(128) { 'A'.code.toByte() })

            ContentSettingsManager.validateSqliteMagic(validDb)
            assertThrows(IOException::class.java) {
                ContentSettingsManager.validateSqliteMagic(shortFile)
            }
            assertThrows(IOException::class.java) {
                ContentSettingsManager.validateSqliteMagic(badMagic)
            }
        } finally {
            validDb.delete()
            shortFile.delete()
            badMagic.delete()
        }

        // Allowed schema entries
        ContentSettingsManager.validateSchemaEntry("table", "streams", "CREATE TABLE streams (uid INTEGER)")
        ContentSettingsManager.validateSchemaEntry("index", "idx_streams", "CREATE INDEX idx_streams ON streams(uid)")
        ContentSettingsManager.validateSchemaEntry("index", "sqlite_autoindex_1", null)

        // Forbidden schema entries
        assertThrows(IOException::class.java) {
            ContentSettingsManager.validateSchemaEntry("trigger", "evil_trig", "CREATE TRIGGER evil_trig ...")
        }
        assertThrows(IOException::class.java) {
            ContentSettingsManager.validateSchemaEntry("view", "evil_view", "CREATE VIEW evil_view AS SELECT 1")
        }
        assertThrows(IOException::class.java) {
            ContentSettingsManager.validateSchemaEntry(
                "table",
                "evil_vtab",
                "CREATE   virtual\nTABLE evil_vtab USING fts5(x)",
            )
        }
        assertThrows(IOException::class.java) {
            ContentSettingsManager.validateSchemaEntry("unknown", "x", null)
        }
    }

    private class SerializableInvocationHandler : InvocationHandler, Serializable {
        override fun invoke(proxy: Any?, method: java.lang.reflect.Method?, args: Array<out Any>?): Any? = null
    }
}
