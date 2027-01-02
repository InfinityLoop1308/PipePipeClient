package org.schabi.newpipe.cast

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CastV2AudioClientTest {

    @Test
    fun castMessageRoundTripPreservesFields() {
        val payload = """{"type":"LAUNCH","appId":"CC1AD845","requestId":1}"""
        val encoded = CastV2AudioClient.encodeCastMessage(
            sourceId = "sender-0",
            destinationId = "receiver-0",
            namespace = "urn:x-cast:com.google.cast.receiver",
            payloadUtf8 = payload,
        )
        val decoded = CastV2AudioClient.decodeCastMessage(encoded)
        assertNotNull(decoded)
        assertEquals("sender-0", decoded!!.sourceId)
        assertEquals("receiver-0", decoded.destinationId)
        assertEquals("urn:x-cast:com.google.cast.receiver", decoded.namespace)
        assertEquals(payload, decoded.payloadUtf8)
    }

    @Test
    fun truncatedCastMessageFailsClosed() {
        val encoded = CastV2AudioClient.encodeCastMessage(
            sourceId = "sender-0",
            destinationId = "receiver-0",
            namespace = "urn:x-cast:com.google.cast.heartbeat",
            payloadUtf8 = """{"type":"PING"}""",
        )
        val truncated = encoded.copyOf(encoded.size - 5)
        assertNull(CastV2AudioClient.decodeCastMessage(truncated))
    }

    @Test
    fun lanPrivateIpv4ValidationBlocksPublicLoopbackAndIpv6() {
        assertTrue(AudioCastHttpRelay.isLanPrivateIpv4("192.168.1.50"))
        assertTrue(AudioCastHttpRelay.isLanPrivateIpv4("10.0.0.5"))
        assertTrue(AudioCastHttpRelay.isLanPrivateIpv4("172.16.0.10"))
        assertFalse(AudioCastHttpRelay.isLanPrivateIpv4("127.0.0.1"))
        assertFalse(AudioCastHttpRelay.isLanPrivateIpv4("8.8.8.8"))
        assertFalse(AudioCastHttpRelay.isLanPrivateIpv4("fd12:3456:789a::1"))
        assertFalse(AudioCastHttpRelay.isLanPrivateIpv4("2001:db8::1"))
    }

    @Test
    fun googleCastIdNormalizationDeduplicatesDashes() {
        assertEquals(
            CastV2AudioClient.normalizeGoogleCastId("c6519f25-63fd-574c-5d3a-a8d218e2d454"),
            CastV2AudioClient.normalizeGoogleCastId("C6519F2563FD574C5D3AA8D218E2D454"),
        )
    }

    @Test
    fun clientRangeAndContentRangeParsersEnforceBounds() {
        assertEquals(
            AudioCastHttpRelay.ClientRange(false, 0L, null),
            AudioCastHttpRelay.parseClientRange(null),
        )
        assertEquals(
            AudioCastHttpRelay.ClientRange(true, 0L, null),
            AudioCastHttpRelay.parseClientRange("bytes=0-"),
        )
        assertEquals(
            AudioCastHttpRelay.ClientRange(true, 1024L, 4095L),
            AudioCastHttpRelay.parseClientRange("bytes=1024-4095"),
        )
        assertEquals(
            AudioCastHttpRelay.ClientRange(false, 0L, null),
            AudioCastHttpRelay.parseClientRange("bytes=500-100"),
        )
        assertEquals(
            AudioCastHttpRelay.ContentRangeInfo(0L, 1023L, 3180960L),
            AudioCastHttpRelay.parseContentRange("bytes 0-1023/3180960"),
        )
        assertNull(AudioCastHttpRelay.parseContentRange("bytes 0-1023/*"))
        assertNull(AudioCastHttpRelay.parseContentRange("bytes 100-50/1000"))
    }

    @Test
    fun mdnsPtrQueryEncodesRfc6762GoogleCastPacket() {
        val packet = CastController.buildMdnsPtrQuery("_googlecast._tcp.local.")
        // 12B header + (1+11) "_googlecast" + (1+4) "_tcp" + (1+5) "local" + 1 root + 4 QTYPE/QCLASS = 40B
        assertEquals(40, packet.size)
        // Header: ID=0x0000, Flags=0x0000, QDCOUNT=0x0001, AN/NS/AR=0
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0),
            packet.copyOfRange(0, 12),
        )
        // Labels
        assertEquals(11, packet[12].toInt() and 0xFF)
        assertEquals("_googlecast", String(packet, 13, 11, Charsets.UTF_8))
        assertEquals(4, packet[24].toInt() and 0xFF)
        assertEquals("_tcp", String(packet, 25, 4, Charsets.UTF_8))
        assertEquals(5, packet[29].toInt() and 0xFF)
        assertEquals("local", String(packet, 30, 5, Charsets.UTF_8))
        assertEquals(0, packet[35].toInt() and 0xFF)
        // QTYPE=12 (PTR), QCLASS=0x8001 (IN + QU unicast response)
        assertArrayEquals(
            byteArrayOf(0x00, 0x0C, 0x80.toByte(), 0x01),
            packet.copyOfRange(36, 40),
        )

        assertTrue(CastController.isResolvableHostName("cast-speaker.local."))
        assertFalse(CastController.isResolvableHostName("fd12:3456:789a::1"))
        assertFalse(CastController.isResolvableHostName("192.168.1.50"))
        assertFalse(CastController.isResolvableHostName(""))
    }

    @Test
    fun relayContentTypeIgnoresGenericOctetStream() {
        assertEquals(
            "audio/mp4",
            AudioCastHttpRelay.resolveEffectiveContentType(null, "audio/mp4"),
        )
        assertEquals(
            "audio/mp4",
            AudioCastHttpRelay.resolveEffectiveContentType("   ", "audio/mp4"),
        )
        assertEquals(
            "audio/mp4",
            AudioCastHttpRelay.resolveEffectiveContentType("application/octet-stream", "audio/mp4"),
        )
        assertEquals(
            "audio/mp4",
            AudioCastHttpRelay.resolveEffectiveContentType(
                "Application/Octet-Stream; charset=binary",
                "audio/mp4",
            ),
        )
        assertEquals(
            "audio/mp4",
            AudioCastHttpRelay.resolveEffectiveContentType("binary/octet-stream", "audio/mp4"),
        )
        assertEquals(
            "audio/webm; codecs=opus",
            AudioCastHttpRelay.resolveEffectiveContentType("audio/webm; codecs=opus", "audio/mp4"),
        )
    }

    @Test
    fun launchAndLoadResetsStaleMediaSessionState() {
        val client = CastV2AudioClient(
            host = "192.168.1.50",
            onStateUpdate = {},
            onDisconnected = {},
        )
        // Simulate an active prior track received via MEDIA_STATUS.
        client.applyMediaStatus(
            sessionId = 42L,
            playerState = "PLAYING",
            currentTimeSec = 12.5,
            mediaDurationSec = 240.0,
            mediaTitle = "Previous Track",
        )
        assertEquals(42L, client.currentMediaSessionId())
        assertTrue(client.snapshotState().playing)

        // Starting a new track must clear stale mediaSessionId and playing before sending LAUNCH/LOAD.
        var threwIo = false
        try {
            client.launchAndLoad(
                mediaUrl = "http://192.168.1.10:8011/audio/test.m4a",
                mimeType = "audio/mp4",
                title = "Next Track",
                artist = "Artist",
                startPosMs = 5_000L,
                durationHintMs = 180_000L,
            )
        } catch (_: IOException) {
            threwIo = true
        }
        assertTrue("Expected IOException when socket is not connected", threwIo)
        assertEquals(-1L, client.currentMediaSessionId())
        val after = client.snapshotState()
        assertFalse(after.playing)
        assertEquals("Next Track", after.title)
        assertEquals(5_000L, after.pos)
        assertEquals(180_000L, after.dur)
    }
}
