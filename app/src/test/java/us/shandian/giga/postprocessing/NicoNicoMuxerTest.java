package us.shandian.giga.postprocessing;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class NicoNicoMuxerTest {

    @Test
    public void buildFfmpegArgumentsBuildsExplicitArgvForVideoAndAudio() {
        final List<String> args = NicoNicoMuxer.buildFfmpegArguments(
                "https://delivery.domand.nicovideo.jp/hls/audio/index.m3u8",
                "domand_bid=abc123; path=/",
                "https://delivery.domand.nicovideo.jp/hls/track2.m3u8",
                "saf:12.mp4");

        assertEquals(Arrays.asList(
                "-headers", "Cookie: domand_bid=abc123; path=/",
                "-protocol_whitelist", "https,tls,tcp,crypto",
                "-i", "https://delivery.domand.nicovideo.jp/hls/audio/index.m3u8",
                "-headers", "Cookie: domand_bid=abc123; path=/",
                "-protocol_whitelist", "https,tls,tcp,crypto",
                "-i", "https://delivery.domand.nicovideo.jp/hls/track2.m3u8",
                "-c", "copy",
                "-bsf:a", "aac_adtstoasc",
                "saf:12.mp4"), args);
    }

    @Test
    public void buildFfmpegArgumentsRejectsNonHttpsUrlsAndControlChars() {
        assertThrows(IllegalArgumentException.class, () -> NicoNicoMuxer.buildFfmpegArguments(
                "http://delivery.domand.nicovideo.jp/hls/index.m3u8",
                "domand_bid=abc",
                "",
                "saf:1.mp4"));

        assertThrows(IllegalArgumentException.class, () -> NicoNicoMuxer.buildFfmpegArguments(
                "file:///data/data/app/secrets",
                "domand_bid=abc",
                "",
                "saf:1.mp4"));

        assertThrows(IllegalArgumentException.class, () -> NicoNicoMuxer.buildFfmpegArguments(
                "https://delivery.domand.nicovideo.jp/hls/index.m3u8",
                "domand_bid=abc",
                "http://delivery.domand.nicovideo.jp/hls/audio.m3u8",
                "saf:1.mp4"));

        assertThrows(IllegalArgumentException.class, () -> NicoNicoMuxer.buildFfmpegArguments(
                "https://delivery.domand.nicovideo.jp/hls/index.m3u8",
                "domand_bid=abc\r\nX-Injected: 1",
                "",
                "saf:1.mp4"));

        assertThrows(IllegalArgumentException.class, () -> NicoNicoMuxer.buildFfmpegArguments(
                "https://delivery.domand.nicovideo.jp/hls/index.m3u8",
                "domand_bid=abc\nX-Injected: 1",
                "",
                "saf:1.mp4"));
    }
}
