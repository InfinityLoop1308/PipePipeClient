package us.shandian.giga.postprocessing;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.Statistics;
import com.arthenica.ffmpegkit.StatisticsCallback;
import okhttp3.HttpUrl;
import org.schabi.newpipe.streams.io.SharpStream;
import us.shandian.giga.get.DownloadMission;
import us.shandian.giga.io.CircularFileWriter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class NicoNicoMuxer extends Postprocessing{
    private static final String ALLOWED_PROTOCOLS = "https,tls,tcp,crypto";

    NicoNicoMuxer() {
        super(true, true, NICONICO_MUXER);
    }

    static boolean isValidHttpsUrl(@Nullable final String candidate) {
        if (candidate == null || candidate.isEmpty() || containsControlChars(candidate)) {
            return false;
        }
        final HttpUrl parsed = HttpUrl.parse(candidate);
        return parsed != null && parsed.isHttps() && !parsed.host().isEmpty();
    }

    private static boolean containsControlChars(@NonNull final String value) {
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                return true;
            }
        }
        return false;
    }

    @NonNull
    static List<String> buildFfmpegArguments(
            @NonNull final String url,
            @NonNull final String cookie,
            @Nullable final String audioUrl,
            @NonNull final String outputStream) {
        if (!isValidHttpsUrl(url)) {
            throw new IllegalArgumentException("Blocked non-HTTPS NicoNico video URL");
        }
        if (containsControlChars(cookie)) {
            throw new IllegalArgumentException("Blocked control characters in NicoNico cookie");
        }
        final boolean hasAudio = audioUrl != null && !audioUrl.isEmpty();
        if (hasAudio && !isValidHttpsUrl(audioUrl)) {
            throw new IllegalArgumentException("Blocked non-HTTPS NicoNico audio URL");
        }
        if (outputStream.isEmpty() || containsControlChars(outputStream)) {
            throw new IllegalArgumentException("Invalid NicoNico output stream");
        }

        final String cookieHeader = "Cookie: " + cookie;
        final List<String> args = new ArrayList<>(16);
        args.add("-headers");
        args.add(cookieHeader);
        args.add("-protocol_whitelist");
        args.add(ALLOWED_PROTOCOLS);
        args.add("-i");
        args.add(url);
        if (hasAudio) {
            args.add("-headers");
            args.add(cookieHeader);
            args.add("-protocol_whitelist");
            args.add(ALLOWED_PROTOCOLS);
            args.add("-i");
            args.add(audioUrl);
        }
        args.add("-c");
        args.add("copy");
        if (url.contains("audio")) {
            args.add("-bsf:a");
            args.add("aac_adtstoasc");
        }
        args.add(outputStream);
        return args;
    }

    @Override
    int process(String source, Context context, SharpStream out, SharpStream... sources) throws IOException {
        ((CircularFileWriter)out).finalizeFile();
        return OK_RESULT;
    }

    int download(String source, Context context, String[] urls, DownloadMission mission) {
        if (urls == null || urls.length == 0 || urls[0] == null) {
            return DownloadMission.ERROR_POSTPROCESSING;
        }
        final int cookieMarker = urls[0].indexOf("#cookie=");
        if (cookieMarker < 0) {
            return DownloadMission.ERROR_POSTPROCESSING;
        }
        final String stream = FFmpegKitConfig.getSafParameter(context, Uri.parse(source), "w");
        if (stream == null) {
            return DownloadMission.ERROR_POSTPROCESSING;
        }
        final String url = urls[0].substring(0, cookieMarker);
        final String additionalParam;
        try {
            additionalParam = URLDecoder.decode(
                    urls[0].substring(cookieMarker + "#cookie=".length()),
                    StandardCharsets.UTF_8.name());
        } catch (final IOException | IllegalArgumentException e) {
            return DownloadMission.ERROR_POSTPROCESSING;
        }
        final String cookie = additionalParam.split("&length=", 2)[0];
        final String audioUrl = urls.length > 1 ? urls[1] : "";

        final List<String> args;
        try {
            args = buildFfmpegArguments(url, cookie, audioUrl, stream);
        } catch (final IllegalArgumentException e) {
            return DownloadMission.ERROR_POSTPROCESSING;
        }

        FFmpegKitConfig.enableStatisticsCallback(new StatisticsCallback() {
            @Override
            public void apply(Statistics statistics) {
                mission.done += 1;
            }
        });
        FFmpegKit.executeWithArguments(args.toArray(new String[0]));
        return OK_RESULT;
    }
}
