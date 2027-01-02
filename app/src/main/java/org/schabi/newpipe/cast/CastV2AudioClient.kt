package org.schabi.newpipe.cast

import android.annotation.SuppressLint
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.math.roundToInt

/**
 * Pure-FOSS zero-dependency Google Castv2 AudioCast client over TLS TCP :8009.
 *
 * Implements the Castv2 length-prefixed binary protobuf envelope (`CastMessage`), receiver session
 * lifecycle (`CONNECT`, `PING`/`PONG`, `LAUNCH CC1AD845`, `SET_VOLUME`, `STOP`), and media channel
 * controls (`LOAD`, `PLAY`, `PAUSE`, `SEEK`, `GET_STATUS`).
 */
class CastV2AudioClient(
    private val host: String,
    private val port: Int = DEFAULT_CAST_PORT,
    private val onStateUpdate: (CastState) -> Unit,
    private val onDisconnected: () -> Unit,
) {
    private val running = AtomicBoolean(false)
    private val requestId = AtomicInteger(1)
    private val writeLock = Any()

    private var socket: SSLSocket? = null
    private var output: OutputStream? = null
    private var readerThread: Thread? = null
    private var heartbeatThread: Thread? = null

    @Volatile private var transportId: String? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var mediaSessionId: Long = -1L
    @Volatile private var launchLatch: CountDownLatch? = null

    @Volatile private var currentTitle: String = ""
    @Volatile private var playing: Boolean = false
    @Volatile private var positionMs: Long = 0L
    @Volatile private var durationMs: Long = 0L
    @Volatile private var volumePercent: Int = 50
    @Volatile private var lastStatusWallMs: Long = 0L

    private val senderId = "sender-pipepipe-${(SecureRandom().nextInt(90000) + 10000)}"

    @Throws(IOException::class)
    fun connect() {
        if (!AudioCastHttpRelay.isLanPrivateIpv4(host)) {
            throw IOException("Refusing Castv2 connection to non-LAN host: $host")
        }
        val sslSocket = createCastv2Socket(host, port)
        socket = sslSocket
        output = sslSocket.outputStream
        running.set(true)

        readerThread = Thread({ readLoop(sslSocket) }, "CastV2-Reader").apply {
            isDaemon = true
            start()
        }
        heartbeatThread = Thread({ heartbeatLoop() }, "CastV2-Heartbeat").apply {
            isDaemon = true
            start()
        }

        sendJson(RECEIVER_ID, NS_CONNECTION, JSONObject().put("type", "CONNECT"))
        sendJson(
            RECEIVER_ID,
            NS_RECEIVER,
            JSONObject().put("type", "GET_STATUS").put("requestId", requestId.getAndIncrement()),
        )
        Log.i(TAG, "Connected Castv2 TLS channel to $host:$port")
    }

    @Throws(IOException::class)
    fun launchAndLoad(
        mediaUrl: String,
        mimeType: String,
        title: String,
        artist: String,
        startPosMs: Long,
        durationHintMs: Long,
    ) {
        mediaSessionId = -1L
        playing = false
        lastStatusWallMs = 0L
        currentTitle = title
        durationMs = durationHintMs.coerceAtLeast(0L)
        positionMs = startPosMs.coerceAtLeast(0L)
        if (output == null) {
            throw IOException("Castv2 socket not connected")
        }

        var targetTransport = transportId
        if (targetTransport == null) {
            val latch = CountDownLatch(1)
            launchLatch = latch
            sendJson(
                RECEIVER_ID,
                NS_RECEIVER,
                JSONObject()
                    .put("type", "LAUNCH")
                    .put("appId", DEFAULT_MEDIA_RECEIVER_APP_ID)
                    .put("requestId", requestId.getAndIncrement()),
            )
            val launched = latch.await(LAUNCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            launchLatch = null
            targetTransport = transportId
            if (!launched || targetTransport == null) {
                throw IOException("Timed out waiting for Default Media Receiver ($DEFAULT_MEDIA_RECEIVER_APP_ID) on $host")
            }
        }

        sendJson(targetTransport, NS_CONNECTION, JSONObject().put("type", "CONNECT"))

        val metadata = JSONObject()
            .put("metadataType", 3) // MusicTrackMediaMetadata
            .put("title", title)
            .put("artist", artist)

        val mediaObj = JSONObject()
            .put("contentId", mediaUrl)
            .put("contentType", mimeType)
            .put("streamType", "BUFFERED")
            .put("metadata", metadata)
        if (durationHintMs > 0L) {
            mediaObj.put("duration", durationHintMs / 1000.0)
        }

        val loadMsg = JSONObject()
            .put("type", "LOAD")
            .put("requestId", requestId.getAndIncrement())
            .put("autoplay", true)
            .put("currentTime", (startPosMs.coerceAtLeast(0L)) / 1000.0)
            .put("media", mediaObj)

        sendJson(targetTransport, NS_MEDIA, loadMsg)
        Log.i(TAG, "Sent Castv2 LOAD to $host transport=$targetTransport mime=$mimeType")
        emitState()
    }

    fun play() {
        val tid = transportId ?: return
        val msid = mediaSessionId.takeIf { it >= 0L } ?: return
        sendMediaCommand(tid, JSONObject().put("type", "PLAY").put("mediaSessionId", msid))
    }

    fun pause() {
        val tid = transportId ?: return
        val msid = mediaSessionId.takeIf { it >= 0L } ?: return
        sendMediaCommand(tid, JSONObject().put("type", "PAUSE").put("mediaSessionId", msid))
    }

    fun seek(posMs: Long) {
        val tid = transportId ?: return
        val msid = mediaSessionId.takeIf { it >= 0L } ?: return
        val clamped = posMs.coerceAtLeast(0L)
        positionMs = clamped
        lastStatusWallMs = System.currentTimeMillis()
        sendMediaCommand(
            tid,
            JSONObject()
                .put("type", "SEEK")
                .put("mediaSessionId", msid)
                .put("currentTime", clamped / 1000.0),
        )
        emitState()
    }

    fun setVolume(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        volumePercent = clamped
        runCatching {
            sendJson(
                RECEIVER_ID,
                NS_RECEIVER,
                JSONObject()
                    .put("type", "SET_VOLUME")
                    .put("requestId", requestId.getAndIncrement())
                    .put("volume", JSONObject().put("level", clamped / 100.0).put("muted", false)),
            )
        }
        emitState()
    }

    fun requestMediaStatus() {
        val tid = transportId ?: return
        runCatching {
            sendJson(
                tid,
                NS_MEDIA,
                JSONObject()
                    .put("type", "GET_STATUS")
                    .put("requestId", requestId.getAndIncrement()),
            )
        }
    }

    fun stopAndClose() {
        if (!running.getAndSet(false)) return
        runCatching {
            val tid = transportId
            val msid = mediaSessionId
            if (tid != null && msid >= 0L) {
                sendJson(
                    tid,
                    NS_MEDIA,
                    JSONObject()
                        .put("type", "STOP")
                        .put("mediaSessionId", msid)
                        .put("requestId", requestId.getAndIncrement()),
                )
            }
            val sid = sessionId
            if (sid != null) {
                sendJson(
                    RECEIVER_ID,
                    NS_RECEIVER,
                    JSONObject()
                        .put("type", "STOP")
                        .put("sessionId", sid)
                        .put("requestId", requestId.getAndIncrement()),
                )
            }
        }
        runCatching { socket?.close() }
        socket = null
        output = null
        transportId = null
        sessionId = null
        mediaSessionId = -1L
        launchLatch?.countDown()
        Log.i(TAG, "Closed Castv2 session on $host")
    }

    fun snapshotState(): CastState {
        val interpolatedPos = if (playing && lastStatusWallMs > 0L) {
            val delta = (System.currentTimeMillis() - lastStatusWallMs).coerceAtLeast(0L)
            val est = positionMs + delta
            if (durationMs > 0L) est.coerceAtMost(durationMs) else est
        } else {
            positionMs
        }
        return CastState(
            title = currentTitle,
            playing = playing,
            pos = interpolatedPos,
            dur = durationMs,
            speed = 1f,
            index = 0,
            size = 1,
            repeat = 0,
            danmaku = -1,
            volume = volumePercent,
            brightness = -1,
        )
    }

    private fun emitState() {
        onStateUpdate(snapshotState())
    }

    private fun sendMediaCommand(tid: String, payload: JSONObject) {
        payload.put("requestId", requestId.getAndIncrement())
        runCatching { sendJson(tid, NS_MEDIA, payload) }
    }

    @Throws(IOException::class)
    private fun sendJson(destinationId: String, namespace: String, payload: JSONObject) {
        val proto = encodeCastMessage(
            sourceId = senderId,
            destinationId = destinationId,
            namespace = namespace,
            payloadUtf8 = payload.toString(),
        )
        val out = output ?: throw IOException("Castv2 socket not connected")
        synchronized(writeLock) {
            val frameLen = proto.size
            val header = byteArrayOf(
                ((frameLen ushr 24) and 0xFF).toByte(),
                ((frameLen ushr 16) and 0xFF).toByte(),
                ((frameLen ushr 8) and 0xFF).toByte(),
                (frameLen and 0xFF).toByte(),
            )
            out.write(header)
            out.write(proto)
            out.flush()
        }
    }

    private fun heartbeatLoop() {
        while (running.get()) {
            try {
                Thread.sleep(HEARTBEAT_MS)
                if (!running.get()) break
                sendJson(RECEIVER_ID, NS_HEARTBEAT, JSONObject().put("type", "PING"))
            } catch (_: InterruptedException) {
                break
            } catch (e: IOException) {
                Log.w(TAG, "Castv2 heartbeat failed: ${e.message}")
                break
            }
        }
    }

    private fun readLoop(sslSocket: SSLSocket) {
        try {
            val input = DataInputStream(BufferedInputStream(sslSocket.inputStream, 16 * 1024))
            while (running.get()) {
                val frameLen = input.readInt()
                if (frameLen <= 0 || frameLen > MAX_FRAME_BYTES) {
                    throw IOException("Invalid Castv2 frame length: $frameLen")
                }
                val frame = ByteArray(frameLen)
                input.readFully(frame)
                val msg = decodeCastMessage(frame) ?: continue
                handleIncoming(msg)
            }
        } catch (e: IOException) {
            if (running.get()) {
                Log.w(TAG, "Castv2 read loop ended: ${e.message}")
            }
        } finally {
            val wasRunning = running.getAndSet(false)
            launchLatch?.countDown()
            runCatching { sslSocket.close() }
            if (wasRunning) {
                onDisconnected()
            }
        }
    }

    internal fun currentMediaSessionId(): Long = mediaSessionId

    internal fun applyMediaStatus(
        sessionId: Long,
        playerState: String,
        currentTimeSec: Double = -1.0,
        mediaDurationSec: Double = -1.0,
        mediaTitle: String? = null,
    ) {
        if (sessionId >= 0L) {
            mediaSessionId = sessionId
        }
        playing = playerState == "PLAYING" || playerState == "BUFFERING"
        if (currentTimeSec >= 0.0) {
            positionMs = (currentTimeSec * 1000.0).toLong()
            lastStatusWallMs = System.currentTimeMillis()
        }
        if (mediaDurationSec > 0.0) {
            durationMs = (mediaDurationSec * 1000.0).toLong()
        }
        mediaTitle?.takeIf { it.isNotBlank() }?.let { currentTitle = it }
        runCatching {
            Log.i(TAG, "Castv2 MEDIA_STATUS: state=$playerState pos=${positionMs}ms dur=${durationMs}ms")
        }
        emitState()
    }

    private fun handleIncoming(msg: DecodedCastMessage) {
        val json = runCatching { JSONObject(msg.payloadUtf8) }.getOrNull() ?: return
        val type = json.optString("type")
        when (msg.namespace) {
            NS_HEARTBEAT -> {
                if (type == "PING") {
                    runCatching { sendJson(msg.sourceId, NS_HEARTBEAT, JSONObject().put("type", "PONG")) }
                }
            }
            NS_RECEIVER -> {
                if (type == "RECEIVER_STATUS") {
                    val status = json.optJSONObject("status") ?: return
                    status.optJSONObject("volume")?.let { vol ->
                        val lvl = vol.optDouble("level", -1.0)
                        if (lvl in 0.0..1.0) {
                            volumePercent = (lvl * 100.0).roundToInt().coerceIn(0, 100)
                        }
                    }
                    val apps = status.optJSONArray("applications") ?: JSONArray()
                    for (i in 0 until apps.length()) {
                        val app = apps.optJSONObject(i) ?: continue
                        if (app.optString("appId") == DEFAULT_MEDIA_RECEIVER_APP_ID) {
                            val tid = app.optString("transportId").takeIf { it.isNotEmpty() }
                            val sid = app.optString("sessionId").takeIf { it.isNotEmpty() }
                            if (tid != null) {
                                transportId = tid
                                sessionId = sid
                                runCatching {
                                    Log.i(TAG, "Receiver $host ready: app=$DEFAULT_MEDIA_RECEIVER_APP_ID transport=$tid")
                                }
                                launchLatch?.countDown()
                            }
                        }
                    }
                    emitState()
                }
            }
            NS_MEDIA -> {
                if (type == "MEDIA_STATUS") {
                    val list = json.optJSONArray("status") ?: return
                    if (list.length() == 0) return
                    val st = list.optJSONObject(0) ?: return
                    val mediaObj = st.optJSONObject("media")
                    applyMediaStatus(
                        sessionId = st.optLong("mediaSessionId", mediaSessionId),
                        playerState = st.optString("playerState"),
                        currentTimeSec = st.optDouble("currentTime", -1.0),
                        mediaDurationSec = mediaObj?.optDouble("duration", -1.0) ?: -1.0,
                        mediaTitle = mediaObj?.optJSONObject("metadata")?.optString("title"),
                    )
                }
            }
        }
    }

    /**
     * Castv2 receivers expose self-signed device hardware certificates on LAN port 8009.
     * This SSLContext is strictly local to this single validated RFC-1918 :8009 socket and never
     * alters global JVM or OkHttp TLS verification.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    @Throws(IOException::class)
    private fun createCastv2Socket(targetHost: String, targetPort: Int): SSLSocket {
        val deviceTrust = arrayOf<X509TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, deviceTrust, SecureRandom())
        val sock = ctx.socketFactory.createSocket() as SSLSocket
        sock.connect(InetSocketAddress(targetHost, targetPort), CONNECT_TIMEOUT_MS)
        sock.soTimeout = READ_TIMEOUT_MS
        sock.startHandshake()
        return sock
    }

    data class DecodedCastMessage(
        val sourceId: String,
        val destinationId: String,
        val namespace: String,
        val payloadUtf8: String,
    )

    companion object {
        private const val TAG = "CastV2AudioClient"
        const val DEFAULT_CAST_PORT = 8009
        const val DEFAULT_MEDIA_RECEIVER_APP_ID = "CC1AD845"

        private const val RECEIVER_ID = "receiver-0"
        private const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
        private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
        private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
        private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"

        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val HEARTBEAT_MS = 5_000L
        private const val LAUNCH_TIMEOUT_SECONDS = 12L
        private const val MAX_FRAME_BYTES = 64 * 1024

        internal fun normalizeGoogleCastId(rawId: String): String =
            "gcast:" + rawId.replace("-", "").lowercase(Locale.ROOT)

        internal fun encodeCastMessage(
            sourceId: String,
            destinationId: String,
            namespace: String,
            payloadUtf8: String,
        ): ByteArray {
            val out = ByteArrayOutputStream(128 + payloadUtf8.length)
            // field 1: protocol_version = CASTV2_1_0 (0)
            writeVarint(out, (1 shl 3) or 0)
            writeVarint(out, 0)
            // field 2: source_id
            writeStringField(out, 2, sourceId)
            // field 3: destination_id
            writeStringField(out, 3, destinationId)
            // field 4: namespace
            writeStringField(out, 4, namespace)
            // field 5: payload_type = STRING (0)
            writeVarint(out, (5 shl 3) or 0)
            writeVarint(out, 0)
            // field 6: payload_utf8
            writeStringField(out, 6, payloadUtf8)
            return out.toByteArray()
        }

        internal fun decodeCastMessage(bytes: ByteArray): DecodedCastMessage? {
            var idx = 0
            var sourceId = ""
            var destinationId = ""
            var namespace = ""
            var payloadUtf8 = ""
            while (idx < bytes.size) {
                val tagRes = readVarint(bytes, idx) ?: return null
                val tag = tagRes.first
                idx = tagRes.second
                val fieldNum = (tag ushr 3).toInt()
                val wireType = (tag and 0x07).toInt()
                when (wireType) {
                    0 -> {
                        val vRes = readVarint(bytes, idx) ?: return null
                        idx = vRes.second
                    }
                    2 -> {
                        val lenRes = readVarint(bytes, idx) ?: return null
                        val len = lenRes.first.toInt()
                        idx = lenRes.second
                        if (len < 0 || len > bytes.size - idx) return null
                        val str = String(bytes, idx, len, StandardCharsets.UTF_8)
                        idx += len
                        when (fieldNum) {
                            2 -> sourceId = str
                            3 -> destinationId = str
                            4 -> namespace = str
                            6 -> payloadUtf8 = str
                        }
                    }
                    5 -> {
                        if (bytes.size - idx < 4) return null
                        idx += 4
                    }
                    1 -> {
                        if (bytes.size - idx < 8) return null
                        idx += 8
                    }
                    else -> return null
                }
            }
            if (namespace.isEmpty() || payloadUtf8.isEmpty()) return null
            return DecodedCastMessage(sourceId, destinationId, namespace, payloadUtf8)
        }

        private fun writeStringField(out: ByteArrayOutputStream, fieldNum: Int, value: String) {
            val utf8 = value.toByteArray(StandardCharsets.UTF_8)
            writeVarint(out, (fieldNum shl 3) or 2)
            writeVarint(out, utf8.size)
            out.write(utf8)
        }

        private fun writeVarint(out: ByteArrayOutputStream, value: Int) {
            var v = value
            while ((v and 0x7F.inv()) != 0) {
                out.write((v and 0x7F) or 0x80)
                v = v ushr 7
            }
            out.write(v and 0x7F)
        }

        private fun readVarint(buf: ByteArray, start: Int): Pair<Long, Int>? {
            var result = 0L
            var shift = 0
            var idx = start
            while (idx < buf.size && shift < 64) {
                val b = buf[idx++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result to idx
                shift += 7
            }
            return null
        }
    }
}
