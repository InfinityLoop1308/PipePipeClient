package us.shandian.giga.hls.transfer

import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.extractor.services.bilibili.BilibiliService
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

class HttpTransferConnectionFactory(
    private val config: HttpTransferConfig,
    private val requestHeaders: Map<String, String>? = null,
) {
    @Throws(IOException::class)
    fun open(
        rawUrl: String,
        method: String,
        rangeStart: Long?,
        rangeEnd: Long?,
    ): HttpURLConnection {
        val requestUrl = stripCookieFragment(rawUrl)
        val cookie = extractCookie(rawUrl)
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = DownloaderImpl.USER_AGENT
        headers["Accept"] = "*/*"
        headers["Accept-Encoding"] = if (rangeStart == null) "identity" else "*"
        if (BilibiliService.isBiliBiliDownloadUrl(requestUrl)) {
            val biliHeaders = BilibiliService.getUserAgentHeaders(BilibiliService.WWW_REFERER)
            for ((key, value) in biliHeaders) {
                if (!value.isNullOrEmpty()) {
                    headers[key] = if (value.size == 1) value[0] else value.toString()
                }
            }
        }
        if (cookie != null) {
            headers["Cookie"] = cookie
        }
        if (requestHeaders != null) {
            for ((name, value) in requestHeaders) {
                if (name.equals("Range", ignoreCase = true) ||
                    name.equals("Accept-Encoding", ignoreCase = true)
                ) {
                    continue
                }
                headers[name] = value
            }
        }
        if (rangeStart != null) {
            headers["Range"] = formatRange(rangeStart, rangeEnd)
        }

        return DownloaderImpl.openHardenedConnection(
            URL(requestUrl),
            method,
            headers,
            config.connectTimeoutMillis,
            config.readTimeoutMillis,
        )
    }

    fun acceptsRanges(connection: HttpURLConnection): Boolean {
        return connection.getHeaderField("Accept-Ranges").equals("bytes", ignoreCase = true) ||
            connection.getHeaderField("Content-Range") != null
    }

    private fun formatRange(rangeStart: Long, rangeEnd: Long?): String {
        return buildString {
            append("bytes=")
            append(rangeStart)
            append('-')
            if (rangeEnd != null && rangeEnd >= 0) {
                append(rangeEnd)
            }
        }
    }

    private fun stripCookieFragment(rawUrl: String): String {
        return rawUrl.substringBefore("#cookie=")
    }

    private fun extractCookie(rawUrl: String): String? {
        val marker = "#cookie="
        val start = rawUrl.indexOf(marker)
        if (start < 0) {
            return null
        }
        val encoded = rawUrl.substring(start + marker.length).substringBefore('&')
        return URLDecoder.decode(encoded, Charsets.UTF_8.name())
    }
}

inline fun <T> HttpURLConnection.useTransferConnection(
    block: (HttpURLConnection) -> T,
): T {
    try {
        return block(this)
    } finally {
        disconnect()
    }
}
