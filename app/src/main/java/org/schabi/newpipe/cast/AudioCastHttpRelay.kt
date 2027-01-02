package org.schabi.newpipe.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Local LAN-only HTTP/1.1 streaming audio relay for Google Castv2 receivers.
 *
 * Binds strictly to the device's Wi-Fi RFC-1918 IPv4 interface (preferred port 8011), authenticates
 * each session with a 128-bit random URL path token, enforces source-IP pinning to the selected
 * Cast receiver, and proxies Range-capable audio streams through PipePipe's hardened OkHttpClient
 * so IP-bound media URLs play cleanly even when the receiver has restricted internet egress.
 */
class AudioCastHttpRelay(
    private val allowedReceiverHost: String,
    private val upstreamUrl: String,
    private val mimeType: String,
    private val fileExt: String,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val context: Context? = null,
) {
    private val running = AtomicBoolean(false)
    private val rnCounter = AtomicInteger(1)
    private val activeClients = ConcurrentHashMap.newKeySet<Socket>()
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }
    val expectedPath: String = "/audio/$token.$fileExt"

    @Volatile
    var streamUrl: String = ""
        private set

    @Throws(IOException::class)
    fun start(): String {
        val bindAddr = findLanIpv4Address()
            ?: throw IOException("No local Wi-Fi IPv4 address available for AudioCast relay")
        val sock = bindServerSocket(bindAddr)
        serverSocket = sock
        streamUrl = "http://${bindAddr.hostAddress}:${sock.localPort}$expectedPath"
        running.set(true)
        acquireLocks()
        workerPool = Executors.newFixedThreadPool(MAX_WORKERS)
        acceptThread = Thread({ acceptLoop(sock) }, "AudioCastHttpRelay-Accept").apply {
            isDaemon = true
            start()
        }
        Log.i(TAG, "Started AudioCast relay on ${bindAddr.hostAddress}:${sock.localPort} for $allowedReceiverHost")
        return streamUrl
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        activeClients.forEach { runCatching { it.close() } }
        activeClients.clear()
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread = null
        releaseLocks()
        Log.i(TAG, "Stopped AudioCast relay")
    }

    private fun acquireLocks() {
        val appCtx = context?.applicationContext ?: return
        runCatching {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            wl?.setReferenceCounted(false)
            wl?.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = wl
        }.onFailure { Log.w(TAG, "Unable to acquire AudioCast wake lock", it) }
        runCatching {
            val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val wfl = wm?.createWifiLock(mode, WAKE_LOCK_TAG)
            wfl?.setReferenceCounted(false)
            wfl?.acquire()
            wifiLock = wfl
        }.onFailure { Log.w(TAG, "Unable to acquire AudioCast Wi-Fi lock", it) }
    }

    private fun releaseLocks() {
        val wl = wakeLock
        wakeLock = null
        runCatching { if (wl?.isHeld == true) wl.release() }
        val wfl = wifiLock
        wifiLock = null
        runCatching { if (wfl?.isHeld == true) wfl.release() }
    }

    private fun bindServerSocket(bindAddr: Inet4Address): ServerSocket {
        return try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindAddr, PREFERRED_PORT), 8)
            }
        } catch (e: IOException) {
            Log.w(TAG, "Preferred port $PREFERRED_PORT busy, falling back to ephemeral port", e)
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(bindAddr, 0), 8)
            }
        }
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running.get()) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            val pool = workerPool
            if (pool == null || pool.isShutdown) {
                runCatching { client.close() }
                break
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        activeClients.add(socket)
        try {
            if (!running.get()) {
                runCatching { socket.close() }
                return
            }
            socket.use { client ->
                client.soTimeout = CLIENT_TIMEOUT_MS
                val remoteIp = client.inetAddress?.hostAddress
                if (remoteIp != allowedReceiverHost) {
                    Log.w(TAG, "Rejected unauthorized relay client: $remoteIp")
                    writeSimpleStatus(client, 403, "Forbidden")
                    return
                }
                val input = BufferedInputStream(client.getInputStream(), 8192)
                val requestLine = readAsciiLine(input, MAX_LINE_BYTES) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeSimpleStatus(client, 400, "Bad Request")
                    return
                }
                val method = parts[0].uppercase(Locale.ROOT)
                val path = parts[1].substringBefore('?')
                if (method != "GET" && method != "HEAD") {
                    writeSimpleStatus(client, 405, "Method Not Allowed")
                    return
                }
                if (!MessageDigest.isEqual(
                        path.toByteArray(StandardCharsets.US_ASCII),
                        expectedPath.toByteArray(StandardCharsets.US_ASCII),
                    )
                ) {
                    writeSimpleStatus(client, 404, "Not Found")
                    return
                }

                var rangeHeader: String? = null
                var headerCount = 0
                while (headerCount < MAX_HEADERS) {
                    val line = readAsciiLine(input, MAX_LINE_BYTES) ?: break
                    if (line.isEmpty()) break
                    headerCount++
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim()
                        if (name.equals("Range", ignoreCase = true)) {
                            rangeHeader = line.substring(colon + 1).trim()
                        }
                    }
                }

                proxyUpstream(client, method, rangeHeader)
            }
        } finally {
            activeClients.remove(socket)
        }
    }

    private fun buildUpstreamCall(rangeStart: Long, rangeEndInclusive: Long): Call {
        var targetUrl = upstreamUrl
        if (targetUrl.contains("/videoplayback") && !targetUrl.contains("&rn=")) {
            targetUrl += "&rn=${rnCounter.getAndIncrement()}"
        }
        val isYtAndroid = YoutubeParsingHelper.isAndroidStreamingUrl(targetUrl)
        val isYtIos = YoutubeParsingHelper.isIosStreamingUrl(targetUrl)
        val isYtWeb = YoutubeParsingHelper.isWebStreamingUrl(targetUrl) ||
            YoutubeParsingHelper.isTvHtml5SimplyEmbeddedPlayerStreamingUrl(targetUrl)

        val defaultUa = when {
            isYtAndroid -> YoutubeParsingHelper.getAndroidUserAgent(null)
            isYtIos -> YoutubeParsingHelper.getIosUserAgent(null)
            else -> DownloaderImpl.USER_AGENT
        }
        val reqBuilder = Request.Builder()
            .url(targetUrl)
            .header("User-Agent", defaultUa)
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$rangeStart-$rangeEndInclusive")
        if (isYtWeb) {
            reqBuilder.header("Origin", "https://www.youtube.com")
            reqBuilder.header("Referer", "https://www.youtube.com")
        }
        extraHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (isYtAndroid || isYtIos) {
            reqBuilder.post(ByteArray(0).toRequestBody(null))
        } else {
            reqBuilder.get()
        }
        return DownloaderImpl.getInstance().client.newCall(reqBuilder.build())
    }

    private fun copyBounded(input: InputStream, out: BufferedOutputStream, maxBytes: Long): Long {
        val buf = ByteArray(IO_BUF_BYTES)
        var remaining = maxBytes
        var copied = 0L
        while (running.get() && remaining > 0L) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            out.write(buf, 0, n)
            copied += n.toLong()
            remaining -= n.toLong()
        }
        out.flush()
        return copied
    }

    private inline fun <T> withTrackedCall(call: Call, block: (Response) -> T): T {
        activeCalls.add(call)
        if (!running.get()) {
            activeCalls.remove(call)
            call.cancel()
            throw IOException("AudioCast relay stopped")
        }
        return try {
            call.execute().use(block)
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun streamSingleChunk(out: BufferedOutputStream, start: Long, endInclusive: Long): Long {
        val expected = endInclusive - start + 1L
        if (expected <= 0L) return 0L
        return withTrackedCall(buildUpstreamCall(start, endInclusive)) { resp ->
            if (resp.code != 206) {
                Log.w(TAG, "Upstream chunk $start-$endInclusive returned HTTP ${resp.code}")
                return@withTrackedCall 0L
            }
            copyBounded(resp.body.byteStream(), out, expected)
        }
    }

    private fun proxyUpstream(client: Socket, method: String, rangeHeader: String?) {
        val clientRange = parseClientRange(rangeHeader)
        val firstEnd = if (method == "HEAD") {
            clientRange.start
        } else {
            val maxWindowEnd = if (clientRange.start <= Long.MAX_VALUE - (UPSTREAM_CHUNK_BYTES - 1L)) {
                clientRange.start + UPSTREAM_CHUNK_BYTES - 1L
            } else {
                Long.MAX_VALUE
            }
            clientRange.endInclusive?.let { minOf(it, maxWindowEnd) } ?: maxWindowEnd
        }

        try {
            val out = BufferedOutputStream(client.getOutputStream(), IO_BUF_BYTES)
            var nextPos = -1L
            var finalEnd = -1L

            withTrackedCall(buildUpstreamCall(clientRange.start, firstEnd)) { resp ->
                val contentType = resolveEffectiveContentType(resp.header("Content-Type"), mimeType)
                val crInfo = if (resp.code == 206) parseContentRange(resp.header("Content-Range")) else null

                if (crInfo != null) {
                    val totalSize = crInfo.totalLength
                    if (clientRange.start >= totalSize) {
                        writeSimpleStatus(client, 416, "Range Not Satisfiable")
                        return
                    }
                    finalEnd = clientRange.endInclusive?.coerceAtMost(totalSize - 1L) ?: (totalSize - 1L)
                    val totalTransferBytes = (finalEnd - clientRange.start + 1L).coerceAtLeast(0L)
                    val downStatus = if (clientRange.hadRange) 206 else 200
                    val downText = if (downStatus == 206) "Partial Content" else "OK"

                    val sb = StringBuilder(256)
                    sb.append("HTTP/1.1 ").append(downStatus).append(' ').append(downText).append("\r\n")
                    sb.append("Content-Type: ").append(contentType).append("\r\n")
                    sb.append("Accept-Ranges: bytes\r\n")
                    sb.append("Cache-Control: no-store\r\n")
                    sb.append("Content-Length: ").append(totalTransferBytes).append("\r\n")
                    if (downStatus == 206) {
                        sb.append("Content-Range: bytes ")
                            .append(clientRange.start).append('-').append(finalEnd)
                            .append('/').append(totalSize).append("\r\n")
                    }
                    sb.append("Connection: close\r\n\r\n")
                    out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()

                    Log.i(
                        TAG,
                        "Relay $method -> HTTP $downStatus (upstream=206, len=$totalTransferBytes, total=$totalSize, range=${rangeHeader ?: "full"})",
                    )

                    if (method == "HEAD" || totalTransferBytes == 0L) {
                        return
                    }
                    val firstChunkCap = (minOf(crInfo.endInclusive, finalEnd) - clientRange.start + 1L).coerceAtLeast(0L)
                    val copiedFirst = copyBounded(resp.body.byteStream(), out, firstChunkCap)
                    nextPos = clientRange.start + copiedFirst
                } else {
                    val statusCode = if (resp.isSuccessful) 200 else resp.code
                    val statusText = if (statusCode == 200) "OK" else resp.message.ifBlank { "Error" }
                    val contentLength = resp.header("Content-Length")

                    val sb = StringBuilder(256)
                    sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
                    sb.append("Content-Type: ").append(contentType).append("\r\n")
                    sb.append("Accept-Ranges: bytes\r\n")
                    sb.append("Cache-Control: no-store\r\n")
                    if (!contentLength.isNullOrBlank()) {
                        sb.append("Content-Length: ").append(contentLength).append("\r\n")
                    }
                    sb.append("Connection: close\r\n\r\n")
                    out.write(sb.toString().toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()

                    Log.i(TAG, "Relay $method -> HTTP $statusCode (len=${contentLength ?: "?"}, range=${rangeHeader ?: "full"})")

                    if (method == "GET" && resp.isSuccessful) {
                        val bodyStream = resp.body.byteStream()
                        val buf = ByteArray(IO_BUF_BYTES)
                        while (running.get()) {
                            val n = bodyStream.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                    return
                }
            }

            while (running.get() && nextPos in 0L..finalEnd) {
                val chunkEnd = minOf(finalEnd, nextPos + UPSTREAM_CHUNK_BYTES - 1L)
                val copied = streamSingleChunk(out, nextPos, chunkEnd)
                if (copied <= 0L) break
                nextPos += copied
            }
        } catch (e: IOException) {
            if (running.get()) {
                Log.d(TAG, "Relay client disconnected or upstream ended: ${e.message}")
            }
        }
    }

    private fun writeSimpleStatus(socket: Socket, code: Int, reason: String) {
        runCatching {
            val payload = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().write(payload.toByteArray(StandardCharsets.ISO_8859_1))
            socket.getOutputStream().flush()
        }
    }

    private fun readAsciiLine(input: BufferedInputStream, maxBytes: Int): String? {
        val buf = ByteArray(maxBytes)
        var len = 0
        while (len < maxBytes) {
            val b = input.read()
            if (b < 0) return if (len == 0) null else String(buf, 0, len, StandardCharsets.ISO_8859_1)
            if (b == '\n'.code) {
                val end = if (len > 0 && buf[len - 1] == '\r'.code.toByte()) len - 1 else len
                return String(buf, 0, end, StandardCharsets.ISO_8859_1)
            }
            buf[len++] = b.toByte()
        }
        return null
    }

    data class ClientRange(
        val hadRange: Boolean,
        val start: Long,
        val endInclusive: Long?,
    )

    data class ContentRangeInfo(
        val start: Long,
        val endInclusive: Long,
        val totalLength: Long,
    )

    companion object {
        private const val TAG = "AudioCastHttpRelay"
        private const val WAKE_LOCK_TAG = "PipePipe:AudioCastRelay"
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L
        const val PREFERRED_PORT = 8011
        private const val MAX_WORKERS = 4
        private const val CLIENT_TIMEOUT_MS = 15_000
        private const val MAX_LINE_BYTES = 4096
        private const val MAX_HEADERS = 64
        private const val IO_BUF_BYTES = 32 * 1024
        private const val UPSTREAM_CHUNK_BYTES = 2L * 1024L * 1024L

        internal fun resolveEffectiveContentType(
            upstreamHeader: String?,
            fallbackMimeType: String,
        ): String {
            val raw = upstreamHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return fallbackMimeType
            val mediaType = raw.substringBefore(';').trim().lowercase(Locale.ROOT)
            if (mediaType.isEmpty() ||
                mediaType == "application/octet-stream" ||
                mediaType == "binary/octet-stream"
            ) {
                return fallbackMimeType
            }
            return raw
        }

        internal fun parseClientRange(rangeHeader: String?): ClientRange {
            if (rangeHeader.isNullOrBlank()) return ClientRange(false, 0L, null)
            val trimmed = rangeHeader.trim()
            if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
                return ClientRange(false, 0L, null)
            }
            val spec = trimmed.substring(6).substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash <= 0) return ClientRange(false, 0L, null)
            val start = spec.substring(0, dash).trim().toLongOrNull()?.takeIf { it >= 0L }
                ?: return ClientRange(false, 0L, null)
            val endStr = spec.substring(dash + 1).trim()
            val end = if (endStr.isEmpty()) {
                null
            } else {
                endStr.toLongOrNull()?.takeIf { it >= start } ?: return ClientRange(false, 0L, null)
            }
            return ClientRange(true, start, end)
        }

        internal fun parseContentRange(header: String?): ContentRangeInfo? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
            val rest = trimmed.substring(6).trim()
            val slash = rest.indexOf('/')
            if (slash <= 0) return null
            val total = rest.substring(slash + 1).trim().toLongOrNull()?.takeIf { it > 0L } ?: return null
            val rangePart = rest.substring(0, slash).trim()
            val dash = rangePart.indexOf('-')
            if (dash <= 0) return null
            val start = rangePart.substring(0, dash).trim().toLongOrNull() ?: return null
            val end = rangePart.substring(dash + 1).trim().toLongOrNull() ?: return null
            if (start < 0L || end < start || end >= total) return null
            return ContentRangeInfo(start, end, total)
        }

        fun findLanIpv4Address(): Inet4Address? {
            val wlan = runCatching { NetworkInterface.getByName("wlan0") }.getOrNull()
            if (wlan != null && wlan.isUp) {
                wlan.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.let { return it }
            }
            val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback || ni.name.startsWith("tun")) continue
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.let { return it }
            }
            return null
        }

        fun isLanPrivateIpv4(host: String): Boolean {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
            return addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress
        }
    }
}
