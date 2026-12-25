package us.shandian.giga.get

import java.io.File
import java.io.IOException

/**
 * Overwrites the download with [source]. The download is overwritten in place instead of being
 * swapped, so that its uri stays valid.
 *
 * @param beforeChunk called before each chunk is copied, may throw to stop the copy
 * @return the number of bytes copied
 */
@JvmOverloads
@Throws(IOException::class)
internal fun DownloadMission.overwriteStorageWith(source: File, beforeChunk: () -> Unit = {}): Long {
    var copied = 0L
    source.inputStream().use { input ->
        storage.getStream().use { output ->
            output.setLength(0)
            output.seek(0)
            val buffer = ByteArray(DownloadMission.BUFFER_SIZE)
            while (true) {
                beforeChunk()
                val read = input.read(buffer)
                if (read == -1) {
                    break
                }
                output.write(buffer, 0, read)
                copied += read.toLong()
            }
        }
    }
    return copied
}
