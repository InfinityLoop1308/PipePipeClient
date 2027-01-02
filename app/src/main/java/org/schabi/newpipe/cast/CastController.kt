package org.schabi.newpipe.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.bilibili.BilibiliService
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.util.ExtractorHelper
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.concurrent.Executors

enum class CastDeviceProtocol {
    PIPEPIPE,
    GOOGLE_CAST_AUDIO,
}

data class CastDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val protocol: CastDeviceProtocol = CastDeviceProtocol.PIPEPIPE,
)

data class CastState(
    val title: String,
    val playing: Boolean,
    val pos: Long,
    val dur: Long,
    val speed: Float,
    val index: Int,
    val size: Int,
    val repeat: Int = 0,
    val danmaku: Int = -1,
    val volume: Int = -1,
    val brightness: Int = -1
)

interface CastListener {
    fun onDevicesChanged(devices: List<CastDevice>) {}
    fun onAuth(ok: Boolean, reason: String?) {}
    fun onState(state: CastState) {}
    fun onPlayResult(ok: Boolean, reason: String?, name: String?) {}
    fun onDisconnected() {}
}

/**
 * Controller side. To save battery nothing runs in the background: discovery runs only while the
 * device picker is shown, state pushes only while the remote panel is visible, and the socket is
 * closed shortly after the last UI goes away.
 */
object CastController {
    private const val TAG = "CastController"
    private const val KEY_TOKENS = "cast_controller_tokens"
    private const val IDLE_CLOSE_MS = 20_000L
    private const val KEY_LAST = "cast_controller_last_device"
    private const val LOCATE_TIMEOUT_MS = 5_000L
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val GOOGLE_CAST_SERVICE_TYPE = "_googlecast._tcp."
    private const val GOOGLE_CAST_MDNS_PTR = "_googlecast._tcp.local."
    private const val MDNS_IPV4_GROUP = "224.0.0.251"
    private const val MDNS_PORT = 5353
    private const val MDNS_DISCOVERY_TIMEOUT_MS = 900L
    private const val GOOGLE_CAST_POLL_MS = 1_000L

    private val main: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val ioExecutor by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "CastController-IO").apply { isDaemon = true }
        }
    }
    private val devices = LinkedHashMap<String, CastDevice>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var discovery: NsdManager.DiscoveryListener? = null
    private var googleCastDiscovery: NsdManager.DiscoveryListener? = null
    private var nsd: NsdManager? = null

    private var client: WebSocketClient? = null
    private var googleCastClient: CastV2AudioClient? = null
    private var audioCastRelay: AudioCastHttpRelay? = null
    private var current: CastDevice? = null
    private var pendingPin: String? = null
    private var authed = false
    private var pendingPlay: String? = null
    private var watching = false
    var listener: CastListener? = null

    private val idleClose = Runnable { disconnect() }
    private val googleCastPoll = object : Runnable {
        override fun run() {
            val gc = googleCastClient
            if (watching && gc != null) {
                listener?.onState(gc.snapshotState())
                gc.requestMediaStatus()
                main.postDelayed(this, GOOGLE_CAST_POLL_MS)
            }
        }
    }

    val connectedDevice: CastDevice? get() = if (authed) current else null

    fun startDiscovery(context: Context) {
        if (discovery != null) return
        devices.clear() // a new session starts from what is on the network now, not from old addresses
        val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
        nsd = manager
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) {
                Log.w(TAG, "discovery failed $code")
                discovery = null
            }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { resolveQueue.add(info); resolveNext() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    val gone = devices.values.firstOrNull {
                        CastProtocol.SERVICE_NAME_PREFIX + it.id.take(8) == info.serviceName
                    }
                    if (gone != null) {
                        devices.remove(gone.id)
                        listener?.onDevicesChanged(devices.values.toList())
                    }
                }
            }
        }
        discovery = l
        manager.discoverServices(CastProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)

        val gcListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onStartDiscoveryFailed(t: String, code: Int) {
                Log.w(TAG, "googlecast discovery failed $code")
                googleCastDiscovery = null
            }
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { resolveQueue.add(info); resolveNext() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    val gone = devices.values.firstOrNull {
                        it.protocol == CastDeviceProtocol.GOOGLE_CAST_AUDIO &&
                            info.serviceName.contains(it.name, ignoreCase = true)
                    }
                    if (gone != null) {
                        devices.remove(gone.id)
                        listener?.onDevicesChanged(devices.values.toList())
                    }
                }
            }
        }
        googleCastDiscovery = gcListener
        runCatching {
            manager.discoverServices(GOOGLE_CAST_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, gcListener)
        }
        probeLanGoogleCastFallback()
    }

    fun stopDiscovery() {
        val l = discovery
        discovery = null
        val gc = googleCastDiscovery
        googleCastDiscovery = null
        resolveQueue.clear()
        if (l != null) runCatching { nsd?.stopServiceDiscovery(l) }
        if (gc != null) runCatching { nsd?.stopServiceDiscovery(gc) }
    }

    private fun probeLanGoogleCastFallback() {
        val lastCastHost = lastDevice()
            ?.takeIf { it.protocol == CastDeviceProtocol.GOOGLE_CAST_AUDIO }
            ?.host
        ioExecutor.execute {
            val candidates = LinkedHashSet<String>()
            if (lastCastHost != null) {
                candidates.add(lastCastHost)
            }
            candidates.addAll(discoverGoogleCastIpv4ViaMdns(MDNS_DISCOVERY_TIMEOUT_MS))
            for (host in candidates) {
                if (!AudioCastHttpRelay.isLanPrivateIpv4(host)) continue
                val found = probeEurekaInfo(host) ?: continue
                main.post {
                    if (discovery != null || googleCastDiscovery != null) {
                        devices[found.id] = found
                        listener?.onDevicesChanged(devices.values.toList())
                        if (found.id == locateId) finishLocate(found)
                    }
                }
            }
        }
    }

    internal fun buildMdnsPtrQuery(serviceName: String = GOOGLE_CAST_MDNS_PTR): ByteArray {
        val trimmed = serviceName.trim().trimEnd('.')
        require(trimmed.isNotEmpty()) { "mDNS service name must not be empty" }
        val labels = trimmed.split('.')
        val out = ByteArrayOutputStream(64)
        // RFC 6762 §18.1 DNS header: ID=0, Flags=0 (standard query), QDCOUNT=1, AN/NS/AR=0.
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x01)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        out.write(0x00)
        for (label in labels) {
            val bytes = label.toByteArray(StandardCharsets.UTF_8)
            require(bytes.isNotEmpty() && bytes.size <= 63) {
                "Invalid DNS label length (${bytes.size}) in $serviceName"
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00) // root label terminator
        // QTYPE = 12 (PTR), big-endian
        out.write(0x00)
        out.write(0x0C)
        // QCLASS = 0x8001 (IN + QU unicast-response bit per RFC 6762 §5.4), big-endian
        out.write(0x80)
        out.write(0x01)
        return out.toByteArray()
    }

    private fun discoverGoogleCastIpv4ViaMdns(timeoutMs: Long = MDNS_DISCOVERY_TIMEOUT_MS): Set<String> {
        val localIpv4 = AudioCastHttpRelay.findLanIpv4Address() ?: return emptySet()
        val localIpStr = localIpv4.hostAddress
        val query = buildMdnsPtrQuery(GOOGLE_CAST_MDNS_PTR)
        val responders = LinkedHashSet<String>()
        runCatching {
            val mdnsGroup = InetAddress.getByName(MDNS_IPV4_GROUP)
            DatagramSocket(InetSocketAddress(localIpv4, 0)).use { socket ->
                val sendPacket = DatagramPacket(query, query.size, mdnsGroup, MDNS_PORT)
                socket.send(sendPacket)
                val recvBuf = ByteArray(1500)
                val deadlineNs = System.nanoTime() + timeoutMs.coerceAtLeast(1L) * 1_000_000L
                while (true) {
                    val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
                    if (remainingMs <= 0L) break
                    socket.soTimeout = remainingMs.coerceAtLeast(1L).toInt()
                    val recvPacket = DatagramPacket(recvBuf, recvBuf.size)
                    try {
                        socket.receive(recvPacket)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val sender = recvPacket.address
                    if (sender is Inet4Address) {
                        val ip = sender.hostAddress
                        if (ip != null && ip != localIpStr && AudioCastHttpRelay.isLanPrivateIpv4(ip)) {
                            responders.add(ip)
                        }
                    }
                }
            }
        }.onFailure {
            Log.d(TAG, "IPv4 mDNS PTR discovery fallback failed: ${it.message}")
        }
        return responders
    }

    private fun probeEurekaInfo(host: String): CastDevice? {
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, 8008), 1_200)
                sock.soTimeout = 1_500
                val req = "GET /setup/eureka_info HTTP/1.1\r\n" +
                    "Host: $host:8008\r\n" +
                    "Accept: application/json\r\n" +
                    "Connection: close\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(StandardCharsets.ISO_8859_1))
                sock.getOutputStream().flush()

                val input = BufferedInputStream(sock.getInputStream(), 4096)
                val headerBuf = ByteArrayOutputStream(1024)
                val tmp = ByteArray(2048)
                var headerEnd = -1
                while (headerEnd < 0 && headerBuf.size() < 16_384) {
                    val n = input.read(tmp)
                    if (n < 0) break
                    headerBuf.write(tmp, 0, n)
                    val arr = headerBuf.toByteArray()
                    for (idx in 0..(arr.size - 4)) {
                        if (arr[idx] == '\r'.code.toByte() &&
                            arr[idx + 1] == '\n'.code.toByte() &&
                            arr[idx + 2] == '\r'.code.toByte() &&
                            arr[idx + 3] == '\n'.code.toByte()
                        ) {
                            headerEnd = idx
                            break
                        }
                    }
                }
                if (headerEnd < 0) return null
                val rawArr = headerBuf.toByteArray()
                val headerStr = String(rawArr, 0, headerEnd, StandardCharsets.ISO_8859_1)
                val lines = headerStr.split("\r\n")
                if (lines.isEmpty() || !lines[0].startsWith("HTTP/1.1 200")) return null

                var contentLength = -1
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val colon = line.indexOf(':')
                    if (colon > 0 && line.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) {
                        contentLength = line.substring(colon + 1).trim().toIntOrNull() ?: -1
                    }
                }
                if (contentLength > 65_536) return null

                val bodyBuf = ByteArrayOutputStream(if (contentLength > 0) contentLength else 2048)
                val bodyStart = headerEnd + 4
                if (bodyStart < rawArr.size) {
                    bodyBuf.write(rawArr, bodyStart, rawArr.size - bodyStart)
                }
                val limit = if (contentLength > 0) contentLength else 65_536
                while (bodyBuf.size() < limit) {
                    val toRead = minOf(tmp.size, limit - bodyBuf.size())
                    val n = input.read(tmp, 0, toRead)
                    if (n < 0) break
                    bodyBuf.write(tmp, 0, n)
                }
                val body = bodyBuf.toByteArray().toString(StandardCharsets.UTF_8).trim()
                if (body.isEmpty()) return null
                val json = JSONObject(body)
                val name = json.optString("name").takeIf { it.isNotBlank() } ?: return null
                val udn = json.optString("ssdp_udn").takeIf { it.isNotBlank() } ?: "gcast-$host"
                CastDevice(
                    id = CastV2AudioClient.normalizeGoogleCastId(udn),
                    name = name,
                    host = host,
                    port = CastV2AudioClient.DEFAULT_CAST_PORT,
                    protocol = CastDeviceProtocol.GOOGLE_CAST_AUDIO,
                )
            }
        }.getOrNull()
    }

    fun devices(): List<CastDevice> = devices.values.toList()

    private var locateId: String? = null
    private var locateCallback: ((CastDevice?) -> Unit)? = null
    private var locateStartedDiscovery = false
    private val locateTimeout = Runnable { finishLocate(null) }

    /**
     * Finds a receiver's current address, since its port changes every time it restarts.
     * Calls [callback] with null after a short timeout. Discovery is stopped again afterwards.
     */
    fun locate(context: Context, id: String, callback: (CastDevice?) -> Unit) {
        cancelLocate()
        locateStartedDiscovery = discovery == null
        startDiscovery(context)
        devices.remove(id)
        locateId = id
        locateCallback = callback
        main.postDelayed(locateTimeout, LOCATE_TIMEOUT_MS)
    }

    fun cancelLocate() {
        main.removeCallbacks(locateTimeout)
        locateId = null
        locateCallback = null
        if (locateStartedDiscovery) {
            locateStartedDiscovery = false
            stopDiscovery()
        }
    }

    private fun finishLocate(found: CastDevice?) {
        val callback = locateCallback
        cancelLocate()
        callback?.invoke(found)
    }

    fun lastDevice(): CastDevice? {
        val ctx = appContext ?: return null
        val raw = PreferenceManager.getDefaultSharedPreferences(ctx).getString(KEY_LAST, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val proto = runCatching {
                CastDeviceProtocol.valueOf(o.optString("protocol", CastDeviceProtocol.PIPEPIPE.name))
            }.getOrDefault(CastDeviceProtocol.PIPEPIPE)
            val host = o.getString("host")
            if (proto == CastDeviceProtocol.GOOGLE_CAST_AUDIO && !AudioCastHttpRelay.isLanPrivateIpv4(host)) {
                return null
            }
            CastDevice(o.getString("id"), o.getString("name"), host, o.getInt("port"), proto)
        }.getOrNull()
    }

    private fun saveLast(device: CastDevice) {
        val ctx = appContext ?: return
        val o = JSONObject().put("id", device.id).put("name", device.name)
            .put("host", device.host).put("port", device.port)
            .put("protocol", device.protocol.name)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit { putString(KEY_LAST, o.toString()) }
    }

    private fun selectLanIpv4Host(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?.hostAddress
                ?.let { return it }
        }
        @Suppress("DEPRECATION")
        val legacy = info.host
        return if (legacy is Inet4Address && !legacy.isLoopbackAddress && legacy.isSiteLocalAddress) {
            legacy.hostAddress
        } else {
            null
        }
    }

    internal fun isResolvableHostName(hostName: String?): Boolean {
        val candidate = hostName?.trim()?.trimEnd('.') ?: return false
        if (candidate.isEmpty() || candidate.contains(':')) return false
        // Reject dotted-quad IPv4 literals so we only resolve genuine hostnames (e.g. *.local).
        if (candidate.all { it.isDigit() || it == '.' }) return false
        return true
    }

    private fun extractFallbackHostAddress(info: NsdServiceInfo): InetAddress? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.firstOrNull()?.let { return it }
        }
        @Suppress("DEPRECATION")
        return info.host
    }

    private fun registerGoogleCastDevice(info: NsdServiceInfo, ipv4Host: String) {
        val rawId = info.attributes["id"]?.decodeToString() ?: ipv4Host
        val friendlyName = info.attributes["fn"]?.decodeToString() ?: info.serviceName
        val port = if (info.port > 0) info.port else CastV2AudioClient.DEFAULT_CAST_PORT
        val id = CastV2AudioClient.normalizeGoogleCastId(rawId)
        val found = CastDevice(id, friendlyName, ipv4Host, port, CastDeviceProtocol.GOOGLE_CAST_AUDIO)
        devices[id] = found
        listener?.onDevicesChanged(devices.values.toList())
        if (id == locateId) finishLocate(found)
    }

    // NsdManager.resolveService rejects concurrent calls, so resolve one at a time.
    private fun resolveNext() {
        if (resolving) return
        val info = resolveQueue.poll() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd?.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                main.post { resolving = false; resolveNext() }
            }
            override fun onServiceResolved(i: NsdServiceInfo) {
                main.post {
                    resolving = false
                    if (i.serviceType.contains("_googlecast", ignoreCase = true)) {
                        val ipv4Host = selectLanIpv4Host(i)
                        if (ipv4Host != null) {
                            registerGoogleCastDevice(i, ipv4Host)
                        } else {
                            val fallbackAddr = extractFallbackHostAddress(i)
                            if (fallbackAddr != null) {
                                ioExecutor.execute {
                                    val hostName = runCatching { fallbackAddr.hostName }
                                        .getOrNull()?.trim()?.trimEnd('.')
                                    if (!isResolvableHostName(hostName)) {
                                        Log.d(TAG, "Ignoring non-IPv4 _googlecast mDNS record for ${i.serviceName}")
                                        return@execute
                                    }
                                    val resolvedIpv4 = runCatching {
                                        InetAddress.getAllByName(hostName)
                                            .filterIsInstance<Inet4Address>()
                                            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                                            ?.hostAddress
                                    }.getOrNull()
                                    if (resolvedIpv4 != null) {
                                        main.post {
                                            if (discovery != null || googleCastDiscovery != null || locateId != null) {
                                                registerGoogleCastDevice(i, resolvedIpv4)
                                            }
                                        }
                                    } else {
                                        Log.d(TAG, "No LAN IPv4 A record for _googlecast host $hostName")
                                    }
                                }
                            } else {
                                Log.d(TAG, "Ignoring non-IPv4 _googlecast mDNS record for ${i.serviceName}")
                            }
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        val host = selectLanIpv4Host(i) ?: i.host?.hostAddress
                        val id = i.attributes[CastProtocol.TXT_ID]?.decodeToString()
                        val name = i.attributes[CastProtocol.TXT_NAME]?.decodeToString()
                        if (id != null && host != null && id != ownId) {
                            val found = CastDevice(id, name ?: i.serviceName, host, i.port)
                            devices[id] = found
                            listener?.onDevicesChanged(devices.values.toList())
                            if (id == locateId) finishLocate(found)
                        }
                    }
                    resolveNext()
                }
            }
        })
    }

    private var ownId: String? = null
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        ownId = CastReceiver.deviceId(context)
    }

    /** Connects (reusing an open session) and optionally sends a play request once authenticated. */
    fun connect(device: CastDevice, pin: String? = null, thenPlay: String? = null) {
        main.removeCallbacks(idleClose)
        if (device.protocol == CastDeviceProtocol.GOOGLE_CAST_AUDIO) {
            connectGoogleCastAudio(device, thenPlay)
            return
        }
        if (authed && current?.id == device.id && client?.isOpen == true) {
            thenPlay?.let { client?.send(it) }
            return
        }
        disconnect()
        current = device
        pendingPin = pin
        pendingPlay = thenPlay
        // The default connect timeout is infinite, which would leave a stale address hanging forever.
        val c = object : WebSocketClient(
            URI("ws://${device.host}:${device.port}"), Draft_6455(), null, CONNECT_TIMEOUT_MS
        ) {
            override fun onOpen(h: ServerHandshake) {
                val token = tokens().optString(device.id)
                val selfName = appContext?.let { CastReceiver.deviceName(it) }
                    ?: CastReceiver.resolveDeviceName(null)
                send(
                    CastProtocol.msg(CastProtocol.T_HELLO) {
                        put("id", ownId)
                        put("name", selfName)
                        if (token.isNotEmpty()) put("token", token)
                        pendingPin?.let { put("pin", it) }
                    }
                )
            }
            override fun onMessage(message: String) {
                main.post { onFrame(message) }
            }
            override fun onClose(code: Int, reason: String?, remote: Boolean) {
                main.post { if (client === this) { clear(); listener?.onDisconnected() } }
            }
            override fun onError(ex: Exception) {
                Log.w(TAG, "client error", ex)
            }
        }
        c.connectionLostTimeout = 0 // no periodic pings: they would keep the radio awake
        client = c
        c.connect()
    }

    private fun onFrame(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("t")) {
            CastProtocol.T_AUTH -> {
                val ok = json.optBoolean("ok")
                authed = ok
                if (ok) {
                    current?.let { saveLast(it) }
                    json.optString("token").takeIf { it.isNotEmpty() }?.let { saveToken(current!!.id, it) }
                    pendingPlay?.let { client?.send(it) }
                    pendingPlay = null
                    if (watching) client?.send(CastProtocol.msg(CastProtocol.T_WATCH) { put("on", true) })
                } else if (json.optString("reason") != CastProtocol.REASON_NEED_PIN) {
                    // A stale token or wrong PIN: forget the token so the next attempt asks for a PIN.
                    current?.let { saveToken(it.id, "") }
                }
                listener?.onAuth(ok, json.optString("reason").takeIf { it.isNotEmpty() })
            }
            CastProtocol.T_PLAY_RESULT -> listener?.onPlayResult(
                json.optBoolean("ok"),
                json.optString("reason").takeIf { it.isNotEmpty() },
                json.optString("name").takeIf { it.isNotEmpty() }
            )
            CastProtocol.T_STATE -> listener?.onState(
                CastState(
                    json.optString("title"), json.optBoolean("playing"), json.optLong("pos"),
                    json.optLong("dur"), json.optDouble("speed", 1.0).toFloat(),
                    json.optInt("idx"), json.optInt("size"),
                    json.optInt("repeat"), json.optInt("danmaku", -1),
                    json.optInt("volume", -1), json.optInt("brightness", -1)
                )
            )
        }
    }

    fun sendCommand(action: String, value: Double? = null) {
        if (!authed) return
        val gc = googleCastClient
        if (gc != null) {
            ioExecutor.execute {
                when (action) {
                    "play" -> gc.play()
                    "pause" -> gc.pause()
                    "seek" -> value?.let { gc.seek(it.toLong()) }
                    "volume" -> value?.let { gc.setVolume(it.toInt()) }
                }
            }
            return
        }
        client?.send(CastProtocol.msg(CastProtocol.T_CMD) { put("a", action); value?.let { put("v", it) } })
    }

    private fun connectGoogleCastAudio(device: CastDevice, thenPlay: String?) {
        val reuseExisting = authed && current?.id == device.id && googleCastClient != null
        if (!reuseExisting) {
            disconnect()
            current = device
            authed = true
        }
        main.post { listener?.onAuth(true, null) }

        ioExecutor.execute {
            try {
                var gc = googleCastClient
                if (gc == null) {
                    gc = CastV2AudioClient(
                        host = device.host,
                        port = device.port,
                        onStateUpdate = { state -> main.post { listener?.onState(state) } },
                        onDisconnected = {
                            main.post {
                                if (googleCastClient != null && current?.id == device.id) {
                                    audioCastRelay?.stop()
                                    audioCastRelay = null
                                    clear()
                                    listener?.onDisconnected()
                                }
                            }
                        },
                    )
                    gc.connect()
                    googleCastClient = gc
                    main.post { saveLast(device) }
                }
                if (thenPlay != null) {
                    val playJson = JSONObject(thenPlay)
                    val serviceId = playJson.getInt("service")
                    val url = playJson.getString("url")
                    val posMs = playJson.optLong("pos", 0L)
                    val info = ExtractorHelper.getStreamInfo(serviceId, url, true).blockingGet()
                    val bestAudio = selectCastAudioStream(info.audioStreams)
                        ?: throw IllegalStateException("No cast-compatible audio stream found")
                    val format = bestAudio.format
                    val mimeType = when (format) {
                        MediaFormat.M4A -> "audio/mp4"
                        MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS -> "audio/webm"
                        MediaFormat.MP3 -> "audio/mpeg"
                        else -> format?.mimeType ?: "audio/mp4"
                    }
                    val ext = format?.suffix?.takeIf { it.isNotBlank() } ?: "m4a"
                    val relayHeaders = LinkedHashMap<String, String>().apply {
                        if (info.serviceId == ServiceList.BiliBili.serviceId ||
                            BilibiliService.isBiliBiliDownloadUrl(bestAudio.content)
                        ) {
                            val bili = BilibiliService.getUserAgentHeaders(BilibiliService.WWW_REFERER)
                            for ((k, vals) in bili) {
                                if (!vals.isNullOrEmpty()) put(k, vals[0])
                            }
                        }
                        bestAudio.requestHeaders?.let { putAll(it) }
                    }
                    audioCastRelay?.stop()
                    val relay = AudioCastHttpRelay(
                        allowedReceiverHost = device.host,
                        upstreamUrl = bestAudio.content,
                        mimeType = mimeType,
                        fileExt = ext,
                        extraHeaders = relayHeaders,
                        context = appContext,
                    )
                    val relayUrl = relay.start()
                    audioCastRelay = relay

                    main.post {
                        runCatching { PlayerHolder.getInstance().player?.pause() }
                    }
                    val durationHintMs = if (info.duration > 0) info.duration * 1000L else 0L
                    gc.launchAndLoad(
                        mediaUrl = relayUrl,
                        mimeType = mimeType,
                        title = info.name.orEmpty(),
                        artist = info.uploaderName.orEmpty(),
                        startPosMs = posMs,
                        durationHintMs = durationHintMs,
                    )
                    main.post {
                        listener?.onPlayResult(true, null, null)
                        if (watching) {
                            main.removeCallbacks(googleCastPoll)
                            main.postDelayed(googleCastPoll, GOOGLE_CAST_POLL_MS)
                        }
                    }
                } else {
                    main.post { listener?.onState(gc.snapshotState()) }
                    gc.requestMediaStatus()
                }
            } catch (e: Exception) {
                Log.e(TAG, "AudioCast failed for ${device.host}:${device.port}", e)
                runCatching { googleCastClient?.stopAndClose() }
                runCatching { audioCastRelay?.stop() }
                main.post {
                    clear()
                    if (thenPlay != null) {
                        listener?.onPlayResult(false, null, null)
                    }
                    listener?.onDisconnected()
                }
            }
        }
    }

    private fun selectCastAudioStream(streams: List<AudioStream>): AudioStream? {
        val valid = streams.filter { !it.content.isNullOrBlank() && it.content.startsWith("https://") }
        if (valid.isEmpty()) return null
        // Prefer stable non-MCDN URLs, then M4A (AAC-LC, universal hardware support on JBL/Google Cast receivers), then MP3/WebM, highest bitrate.
        return valid.maxWithOrNull(
            compareBy<AudioStream>(
                { if (BilibiliService.isMcdnUrl(it.content)) 0 else 1 },
                {
                    when (it.format) {
                        MediaFormat.M4A -> 3
                        MediaFormat.MP3 -> 2
                        MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS -> 1
                        else -> 0
                    }
                },
                { it.averageBitrate },
            ),
        )
    }

    fun playMessage(serviceId: Int, url: String, posMs: Long): String {
        val plugin = PluginManager.getLoadedManifest(serviceId)
        return CastProtocol.msg(CastProtocol.T_PLAY) {
            put("service", serviceId)
            put("url", url)
            put("pos", posMs)
            if (plugin != null) {
                put("plugin", plugin.pluginId)
                put("pname", plugin.name)
            }
        }
    }

    /** Call with true when a remote panel becomes visible and false when it is hidden. */
    fun setWatching(on: Boolean) {
        watching = on
        main.removeCallbacks(googleCastPoll)
        if (googleCastClient != null) {
            if (on) {
                googleCastClient?.let { listener?.onState(it.snapshotState()) }
                main.postDelayed(googleCastPoll, GOOGLE_CAST_POLL_MS)
            }
            return
        }
        if (authed) client?.send(CastProtocol.msg(CastProtocol.T_WATCH) { put("on", on) })
        main.removeCallbacks(idleClose)
        if (!on && client != null) main.postDelayed(idleClose, IDLE_CLOSE_MS)
    }

    fun disconnect() {
        main.removeCallbacks(idleClose)
        main.removeCallbacks(googleCastPoll)
        val c = client
        val gc = googleCastClient
        val relay = audioCastRelay
        clear()
        runCatching { c?.close() }
        if (gc != null || relay != null) {
            ioExecutor.execute {
                runCatching { gc?.stopAndClose() }
                runCatching { relay?.stop() }
            }
        }
    }

    private fun clear() {
        client = null
        googleCastClient = null
        audioCastRelay = null
        authed = false
        current = null
        pendingPin = null
        pendingPlay = null
    }

    private fun tokens(): JSONObject {
        val ctx = appContext ?: return JSONObject()
        val raw = PreferenceManager.getDefaultSharedPreferences(ctx).getString(KEY_TOKENS, "{}")
        return runCatching { JSONObject(raw!!) }.getOrDefault(JSONObject())
    }

    private fun saveToken(deviceId: String, token: String) {
        val ctx = appContext ?: return
        val all = tokens().put(deviceId, token)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit { putString(KEY_TOKENS, all.toString()) }
    }
}
