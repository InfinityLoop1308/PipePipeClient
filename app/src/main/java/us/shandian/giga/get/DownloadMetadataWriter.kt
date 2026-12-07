package us.shandian.giga.get

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.MediaInformation
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StreamInformation
import org.schabi.newpipe.util.PicassoHelper
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs

/** Adds tags after any download/muxing path, without re-encoding the media streams. */
internal class DownloadMetadataWriter(private val mission: DownloadMission) : Runnable {
    private val workDir = workDirectory(mission)
    private val extension = extensionOf(mission)

    override fun run() {
        try {
            val output = mission.mediaMetadataOutputPath?.let { path ->
                File(path).also {
                    if (!it.isFile) throw IOException("The temporary download with metadata is lost")
                }
            } ?: createOutput()
            if (mission.deleted) return

            // Keep the verified output until the replacement is complete, including across restarts.
            mission.mediaMetadataOutputPath = output.absolutePath
            mission.writeThisToFile()
            val copied = mission.overwriteStorageWith(output)
            mission.done = copied
            mission.length = copied
            mission.mediaMetadataOutputPath = null
        } catch (error: Exception) {
            if (mission.deleted) return
            if (mission.mediaMetadataOutputPath != null) {
                mission.writingMediaMetadata = false
                mission.notifyError(IOException("Could not replace the download with metadata", error))
                return
            }
            // A failed image request or remux must never discard an otherwise playable download.
            Log.w(TAG, "Leaving the original download after metadata processing failed", error)
        } finally {
            if (mission.deleted) cleanup(mission)
        }
        mission.mediaMetadataHandled = true
        mission.writingMediaMetadata = false
        mission.writeThisToFile()
        cleanup(mission)
        mission.notifyFinished()
    }

    private fun createOutput(): File {
        if (!workDir.isDirectory && !workDir.mkdirs()) {
            throw IOException("Could not create the media metadata directory")
        }
        if (workDir.usableSpace < mission.storage.length() + SPARE_BYTES) {
            throw IOException("Not enough space for a copy of the download")
        }
        val input = probe(inputArgument())
        // WebM does not define an embedded cover image. Keep its text tags and container.
        val cover = if (extension == "webm") null else loadCover()
        val output = File(workDir, "output.$extension")
        try {
            remux(input, cover, output)
        } catch (error: Exception) {
            if (cover == null) throw error
            Log.w(TAG, "Could not embed the cover; keeping the title and artist", error)
            remux(input, null, output)
        }
        return output
    }

    private fun loadCover(): Cover? {
        val url = mission.mediaMetadata?.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val bitmap = PicassoHelper.loadDownloadThumbnail(url).get()
                ?: throw IOException("Could not decode the thumbnail")
            val file = File(workDir, "cover.jpg")
            file.outputStream().use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) {
                    throw IOException("Could not convert the thumbnail to JPEG")
                }
            }
            // Picasso may return a shared bitmap, so leave recycling to its cache.
            Cover(file, bitmap.width, bitmap.height)
        } catch (error: Exception) {
            Log.w(TAG, "Could not load the download cover", error)
            null
        }
    }

    private fun remux(input: MediaInformation, cover: Cover?, output: File) {
        val tags = linkedMapOf<String, String>()
        val audioTags = if (mission.kind == 'a') {
            input.streams.firstOrNull { it.type == "audio" }?.tags
        } else null
        listOfNotNull(input.tags, audioTags).forEach { source ->
            source.keys().forEach { key -> tags[key.lowercase(Locale.ROOT)] = source.getString(key) }
        }
        val metadata = requireNotNull(mission.mediaMetadata)
        metadata.title?.takeIf { it.isNotBlank() }?.let { tags["title"] = it }
        metadata.artist?.takeIf { it.isNotBlank() }?.let { tags["artist"] = it }
        if (cover != null && extension !in PICTURE_STREAM_FORMATS) {
            tags["metadata_block_picture"] = cover.pictureTag()
        }
        val tagFile = File(workDir, "tags.txt")
        tagFile.bufferedWriter().use { writer ->
            writer.write(";FFMETADATA1\n")
            tags.forEach { (key, value) ->
                writer.write("${escape(key)}=${escape(value)}\n")
            }
        }
        val command = buildList {
            addAll(listOf("-hide_banner", "-nostats", "-loglevel", "error", "-y", "-copyts", "-i", inputArgument()))
            addAll(listOf("-f", "ffmetadata", "-i", tagFile.absolutePath))
            if (cover != null && extension in PICTURE_STREAM_FORMATS) {
                addAll(listOf("-i", cover.file.absolutePath))
            }
            // Uppercase V excludes existing covers when a replacement cover is supplied.
            addAll(listOf("-map", if (cover == null) "0:v?" else "0:V?"))
            addAll(listOf("-map", "0:a?", "-map", "0:s?", "-map_metadata", "1", "-map_chapters", "0"))
            if (mission.kind == 'a') {
                addAll(listOf("-map_metadata:s:a:0", "1"))
            }
            if (cover != null && extension in PICTURE_STREAM_FORMATS) {
                val pictureIndex = input.streams.count { it.type == "video" && !isCover(it) }
                addAll(listOf("-map", "2:v", "-disposition:v:$pictureIndex", "attached_pic"))
                addAll(listOf("-metadata:s:v:$pictureIndex", "title=Album cover"))
                addAll(listOf("-metadata:s:v:$pictureIndex", "comment=Cover (front)"))
            }
            addAll(listOf("-c", "copy", output.absolutePath))
        }
        val session = FFmpegKit.executeWithArguments(command.toTypedArray())
        if (!ReturnCode.isSuccess(session.returnCode)) {
            throw IOException("Media metadata remux failed (${session.returnCode}): ${session.output}")
        }
        verify(input, probe(output.absolutePath), cover)
    }

    private fun verify(input: MediaInformation, output: MediaInformation, cover: Cover?) {
        fun mediaStreams(info: MediaInformation) = info.streams
            .filter { it.type in listOf("audio", "video", "subtitle") && !isCover(it) }
            .map { listOf(it.type, it.codec, it.width, it.height, it.sampleRate, it.channelLayout) }
            .sortedBy { it.joinToString() }
        val requiredType = if (mission.kind == 'v') "video" else "audio"
        if (input.streams.none { it.type == requiredType && !isCover(it) } ||
            mediaStreams(input) != mediaStreams(output)
        ) {
            throw IOException("The media streams have changed")
        }
        if (input.chapters.size != output.chapters.size || input.chapters.indices.any { index ->
                val before = input.chapters[index]
                val after = output.chapters[index]
                abs(before.startTime.toDouble() - after.startTime.toDouble()) > 0.001 ||
                    abs(before.endTime.toDouble() - after.endTime.toDouble()) > 0.001 ||
                    before.tags?.optString("title") != after.tags?.optString("title")
            }
        ) {
            throw IOException("The chapters have changed")
        }
        val before = input.duration?.toDoubleOrNull()
        val after = output.duration?.toDoubleOrNull()
        if (before != null && (after == null || abs(before - after) > 1.0)) {
            throw IOException("The media duration has changed")
        }
        val metadata = requireNotNull(mission.mediaMetadata)
        for ((key, value) in listOf("title" to metadata.title, "artist" to metadata.artist)) {
            if (!value.isNullOrBlank() && tag(output, key) != value) {
                throw IOException("The download $key was not written")
            }
        }
        if (cover != null) {
            val embedded = output.streams.any { isCover(it) }
            if (!embedded) throw IOException("The download cover was not written")
        }
    }

    // Each FFmpeg/FFprobe command needs its own SAF parameter.
    private fun inputArgument(): String = if (mission.storage.isDirect) {
        File(requireNotNull(mission.storage.uri.path)).absolutePath
    } else {
        FFmpegKitConfig.getSafParameterForRead(mission.context, mission.storage.uri)
    }

    private fun probe(input: String): MediaInformation =
        FFprobeKit.getMediaInformation(input).mediaInformation
            ?: throw IOException("Could not read the download")

    private data class Cover(val file: File, val width: Int, val height: Int) {
        /** FLAC picture block, used by the Vorbis comment standard in Ogg/Opus. */
        fun pictureTag(): String {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(3) // Front cover
                val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
                output.writeInt(mime.size)
                output.write(mime)
                output.writeInt(0) // Empty description
                output.writeInt(width)
                output.writeInt(height)
                output.writeInt(24)
                output.writeInt(0) // No indexed palette
                output.writeInt(file.length().toInt())
                file.inputStream().use { it.copyTo(output) }
            }
            return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
        }
    }

    companion object {
        private const val TAG = "DownloadMetadataWriter"
        private const val SPARE_BYTES = 16L * 1024 * 1024
        private val PICTURE_STREAM_FORMATS = setOf("m4a", "mp4", "mp3", "flac")
        private val AUDIO_FORMATS = PICTURE_STREAM_FORMATS + setOf("opus", "ogg", "webm")

        @JvmStatic
        fun isNeeded(mission: DownloadMission): Boolean =
            mission.mediaMetadataOutputPath != null ||
                (mission.mediaMetadata != null && !mission.mediaMetadataHandled &&
                    when (mission.kind) {
                        'a' -> extensionOf(mission) in AUDIO_FORMATS
                        'v' -> extensionOf(mission) in setOf("mp4", "webm")
                        else -> false
                    })

        @JvmStatic
        fun cleanup(mission: DownloadMission) {
            // Pending missions may be reset before their transient context has been restored.
            if (mission.context == null) return
            workDirectory(mission).deleteRecursively()
        }

        private fun isCover(stream: StreamInformation) =
            stream.allProperties.optJSONObject("disposition")?.optInt("attached_pic") == 1

        private fun extensionOf(mission: DownloadMission) =
            mission.storage.name.orEmpty().substringAfterLast('.').lowercase(Locale.ROOT)

        private fun workDirectory(mission: DownloadMission) =
            File(mission.context.filesDir, "download-media-metadata/${mission.timestamp}")

        private fun tag(info: MediaInformation, key: String): String? {
            val tagSets = listOfNotNull(info.tags) +
                info.streams.filter { it.type == "audio" }.mapNotNull { it.tags }
            for (tags in tagSets) {
                val name = tags.keys().asSequence().firstOrNull { it.equals(key, ignoreCase = true) }
                if (name != null) return tags.getString(name)
            }
            return null
        }

        private fun escape(value: String): String = buildString {
            value.forEach {
                if (it in "\\=;#\n\r") append('\\')
                append(it)
            }
        }
    }
}
