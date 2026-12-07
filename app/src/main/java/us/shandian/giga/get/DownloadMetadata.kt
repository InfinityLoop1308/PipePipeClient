package us.shandian.giga.get

import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.util.image.ImageStrategy
import java.io.Serializable

/** Original stream values; editing the download's filename does not change its tags. */
data class DownloadMetadata(
    val title: String?,
    val artist: String?,
    val thumbnailUrl: String?,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L

        @JvmStatic
        fun from(info: StreamInfo) = DownloadMetadata(
            info.name,
            info.uploaderName,
            info.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: ImageStrategy.imageListToDbUrl(info.thumbnails),
        )
    }
}
