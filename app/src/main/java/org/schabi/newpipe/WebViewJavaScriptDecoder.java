package org.schabi.newpipe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.exceptions.AntiBotException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.services.youtube.YoutubeApiDecoder;
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptDecoder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

public final class WebViewJavaScriptDecoder implements YoutubeJavaScriptDecoder {
    private static final String TAG = "WebViewJsDecoder";
    private static final String PLAYER_URL =
            "https://www.youtube.com/s/player/%s/player_ias.vflset/en_US/base.js";
    private static final String IFRAME_URL = "https://www.youtube.com/iframe_api";
    private static final String[] EMBED_URL_FORMATS = {
            "https://www.youtube-nocookie.com/embed/%s?html5=1",
            "https://www.youtube.com/embed/%s?html5=1"
    };
    private static final long TIMEOUT_MS = 30_000L;
    private static final long PLAYER_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    /**
     * Matches the player URL advertised by an embeddable player page, which carries the hash of
     * the current player in its player configuration.
     */
    private static final Pattern EMBED_PLAYER_PATTERN = Pattern.compile(
            "jsUrl.{0,64}?/s/player/([a-z0-9]{8})/");
    private static final String PLAYER_CACHE_PREFIX = "youtube-player-";
    private static final String PLAYER_CACHE_PREFS = "youtube-player-cache";
    private static final Pattern PLAYER_PATTERN = Pattern.compile(
            "player\\\\/([a-z0-9]{8})\\\\/");
    private static final Pattern SIGNATURE_TIMESTAMP_PATTERN = Pattern.compile(
            "signatureTimestamp\\s*[:=]\\s*(\\d+)");

    private final Context context;
    private final SharedWebViewRuntime runtime;
    private final SharedPreferences preferences;
    private boolean ready;
    private String loadedPlayerId;
    private String preparedPlayerId;
    private String preparedPlayerCode;
    private boolean solverReady;
    private boolean prewarming;

    public WebViewJavaScriptDecoder(final Context context) {
        this.context = context.getApplicationContext();
        runtime = SharedWebViewRuntime.get(this.context);
        preferences = this.context.getSharedPreferences(
                PLAYER_CACHE_PREFS, Context.MODE_PRIVATE);
    }

    public synchronized void prewarm() {
        if (solverReady || prewarming) {
            return;
        }
        prewarming = true;
        final long start = SystemClock.elapsedRealtime();
        try {
            final PlayerData playerData = getPlayerData("");
            decodeBatch(playerData.getPlayerId(), Collections.emptyList(),
                    Collections.emptyList());
            Log.i(TAG, "prewarm=" + (SystemClock.elapsedRealtime() - start) + "ms"
                    + " player=" + playerData.getPlayerId());
        } catch (final IOException | AntiBotException | ParsingException | RuntimeException e) {
            Log.w(TAG, "Could not prewarm local decoder", e);
        } finally {
            prewarming = false;
        }
    }

    @Nonnull
    @Override
    public synchronized PlayerData getPlayerData(@Nonnull final String videoId)
            throws IOException, AntiBotException, ParsingException {
        final long start = SystemClock.elapsedRealtime();
        final String cachedPlayerId = preferences.getString("playerId", null);
        final int cachedTimestamp = preferences.getInt("signatureTimestamp", 0);
        final long expiresAt = preferences.getLong("expiresAt", 0);
        final boolean playerOnDisk = cachedPlayerId != null && cachedTimestamp != 0
                && playerFile(cachedPlayerId).isFile();
        if (playerOnDisk && System.currentTimeMillis() < expiresAt) {
            prepareCachedPlayer(cachedPlayerId);
            logMetadata(start, "disk", cachedPlayerId, preparedPlayerCode.length());
            return new PlayerData(cachedPlayerId, cachedTimestamp);
        }
        try {
            return refreshPlayerData(videoId, start);
        } catch (final IOException | AntiBotException | ParsingException | RuntimeException e) {
            if (!playerOnDisk) {
                throw e;
            }
            // A player file which is already stored keeps producing valid signatures long after
            // its metadata expired, so an unreachable YouTube is no reason to stop playback.
            Log.w(TAG, "Could not refresh player metadata, reusing player " + cachedPlayerId, e);
            try {
                prepareCachedPlayer(cachedPlayerId);
            } catch (final IOException | RuntimeException cachedFailure) {
                cachedFailure.addSuppressed(e);
                throw cachedFailure;
            }
            logMetadata(start, "disk-stale", cachedPlayerId, preparedPlayerCode.length());
            return new PlayerData(cachedPlayerId, cachedTimestamp);
        }
    }

    private void prepareCachedPlayer(@Nonnull final String playerId) throws IOException {
        preparedPlayerCode = readFile(playerFile(playerId));
        preparedPlayerId = playerId;
    }

    @Nonnull
    private PlayerData refreshPlayerData(@Nonnull final String videoId, final long start)
            throws IOException, AntiBotException, ParsingException {
        try {
            final String playerId = findPlayerId(videoId);
            final File playerFile = playerFile(playerId);
            final boolean diskCached = playerFile.isFile();
            final String playerCode = diskCached
                    ? readFile(playerFile) : fetchAndCachePlayer(playerId, playerFile);
            final Matcher timestampMatcher = SIGNATURE_TIMESTAMP_PATTERN.matcher(playerCode);
            if (!timestampMatcher.find()) {
                throw new ParsingException("Could not find signature timestamp");
            }
            preparedPlayerId = playerId;
            preparedPlayerCode = playerCode;
            final int signatureTimestamp = Integer.parseInt(timestampMatcher.group(1));
            preferences.edit()
                    .putString("playerId", playerId)
                    .putInt("signatureTimestamp", signatureTimestamp)
                    .putLong("expiresAt", System.currentTimeMillis() + PLAYER_CACHE_TTL_MS)
                    .apply();
            logMetadata(start, diskCached ? "disk-refresh" : "network",
                    playerId, playerCode.length());
            return new PlayerData(playerId, signatureTimestamp);
        } catch (final NumberFormatException e) {
            throw new ParsingException("Invalid signature timestamp", e);
        }
    }

    /**
     * Read the hash of the current player from one of the pages which advertise it.
     *
     * <p>
     * YouTube answers the iframe API with a bot check page when it considers the address to be
     * too busy, which broke every playback because it used to be the only source. An embeddable
     * player page carries the same hash in its player configuration, so it is asked first, and
     * {@code youtube-nocookie.com} comes before {@code www.youtube.com} because it is a separate
     * host which YouTube limits on its own.
     * </p>
     */
    @Nonnull
    private String findPlayerId(@Nonnull final String videoId)
            throws IOException, AntiBotException, ParsingException {
        final List<String> urls = new ArrayList<>();
        for (final String format : EMBED_URL_FORMATS) {
            urls.add(String.format(format, videoId));
        }
        urls.add(IFRAME_URL);

        Exception failure = null;
        for (final String url : urls) {
            try {
                final String body = DownloaderImpl.getInstance().get(url).responseBody();
                final Matcher matcher = (IFRAME_URL.equals(url)
                        ? PLAYER_PATTERN : EMBED_PLAYER_PATTERN).matcher(body);
                if (matcher.find()) {
                    return matcher.group(1);
                }
                throw new ParsingException("Could not find YouTube player ID in " + url);
            } catch (final IOException | AntiBotException | ParsingException | RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else if (failure != e) {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure instanceof IOException) {
            throw (IOException) failure;
        }
        if (failure instanceof AntiBotException) {
            throw (AntiBotException) failure;
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        throw (ParsingException) failure;
    }

    private File playerFile(final String playerId) {
        return new File(context.getFilesDir(), PLAYER_CACHE_PREFIX + playerId + ".js");
    }

    private static void logMetadata(final long start, final String source,
                                    final String playerId, final int length) {
        Log.i(TAG, "metadata=" + (SystemClock.elapsedRealtime() - start) + "ms"
                + " source=" + source + " player=" + playerId + " chars=" + length);
    }

    @Nonnull
    @Override
    public synchronized YoutubeApiDecoder.BatchDecodeResult decodeBatch(
            @Nonnull final String playerId,
            @Nullable final List<String> signatures,
            @Nullable final List<String> throttlingParameters)
            throws IOException, AntiBotException, ParsingException {
        ensureReady();
        final JSONObject request = new JSONObject();
        final JSONArray requests = new JSONArray();
        try {
            if (throttlingParameters != null && !throttlingParameters.isEmpty()) {
                requests.put(makeRequest("n", throttlingParameters));
            }
            if (signatures != null && !signatures.isEmpty()) {
                requests.put(makeRequest("sig", signatures));
            }
            request.put("playerId", playerId);
            request.put("requests", requests);
            final long localStart = SystemClock.elapsedRealtime();
            if (!playerId.equals(loadedPlayerId)) {
                solverReady = false;
                final String playerCode = playerId.equals(preparedPlayerId)
                        && preparedPlayerCode != null
                        ? preparedPlayerCode : fetchPlayer(playerId);
                uploadPlayer(playerId, playerCode);
            }
            if (playerId.equals(preparedPlayerId)) {
                preparedPlayerId = null;
                preparedPlayerCode = null;
            }
            final JSONObject localJson = evaluate(request);
            final long localMs = SystemClock.elapsedRealtime() - localStart;
            final YoutubeApiDecoder.BatchDecodeResult local = parseResult(localJson,
                    throttlingParameters != null && !throttlingParameters.isEmpty(),
                    signatures != null && !signatures.isEmpty());
            solverReady = true;
            Log.i(TAG, "player=" + playerId
                    + " cold=" + localJson.optBoolean("cold")
                    + " v8=" + localJson.optLong("elapsedMs") + "ms"
                    + " local=" + localMs + "ms");

            return local;
        } catch (final IOException | AntiBotException | ParsingException | RuntimeException e) {
            Log.e(TAG, "decode failed for player=" + playerId, e);
            throw e;
        } catch (final Exception e) {
            Log.e(TAG, "decode failed for player=" + playerId, e);
            throw new ParsingException("Local V8 decoding failed", e);
        }
    }

    private void ensureReady() throws ParsingException {
        if (ready) {
            return;
        }
        Log.i(TAG, "initializing V8");
        try {
            runtime.ensureReady(TIMEOUT_MS, "V8 initialization");
            runtime.evaluateJavascriptBlocking("if(!Object.hasOwn){Object.hasOwn=function(o,p){"
                            + "return Object.prototype.hasOwnProperty.call(o,p)}};"
                            + "if(!Array.prototype.at){Array.prototype.at=function(i){"
                            + "i=Math.trunc(i)||0;if(i<0)i+=this.length;return this[i]}};"
                            + loadAsset("ejs/yt.solver.polyfills.es5.js")
                            + loadAsset("ejs/yt.solver.lib.es5.min.js")
                            + ";var meriyah=lib.meriyah,astring=lib.astring;true",
                    TIMEOUT_MS, "V8 library initialization");
            final String value = runtime.evaluateJavascriptBlocking(
                    loadAsset("ejs/yt.solver.core.es5.min.js") + ";typeof jsc==='function'",
                    TIMEOUT_MS, "V8 core initialization");
            if (!"true".equals(value)) {
                throw new ParsingException("EJS initialization returned " + value);
            }
            Log.i(TAG, "V8 initialized");
        } catch (final ParsingException e) {
            throw e;
        } catch (final Exception e) {
            throw new ParsingException("Could not initialize WebView V8", e);
        }
        ready = true;
    }

    private JSONObject evaluate(final JSONObject request) throws Exception {
        final String script = "(function(i){try{var s=performance.now(),cold="
                + "window.__ejsPlayerId!==i.playerId;if(cold){var r=jsc({type:'player',"
                + "player:window.__ejsPlayer,requests:i.requests,output_preprocessed:true});"
                + "window.__ejsSolvers={};Function('_result',r.preprocessed_player)("
                + "window.__ejsSolvers);window.__ejsPlayerId=i.playerId;window.__ejsPlayer=null;"
                + "delete r.preprocessed_player}else{r={type:'result',responses:i.requests.map("
                + "function(q){var f=window.__ejsSolvers[q.type];if(!f)return{type:'error',"
                + "error:'Failed to extract '+q.type+' function'};try{var d={};q.challenges."
                + "forEach(function(v){d[v]=f(v)});return{type:'result',data:d}}catch(e){return{"
                + "type:'error',error:e instanceof Error?e.message+'\\n'+e.stack:String(e)}}})}}"
                + "return JSON.stringify({"
                + "ok:true,cold:cold,elapsedMs:Math.round(performance.now()-s),result:r})}catch(e){"
                + "return JSON.stringify({ok:false,error:String(e),stack:e&&e.stack})}})("
                + request + ")";
        final String value = runtime.evaluateJavascriptBlocking(script, TIMEOUT_MS,
                "V8 decoding");
        if (value == null || "null".equals(value)) {
            throw new IllegalStateException("V8 returned null");
        }
        final JSONObject wrapper = new JSONObject(new JSONArray("[" + value + "]").getString(0));
        if (!wrapper.optBoolean("ok")) {
            throw new ParsingException("V8 error: " + wrapper.optString("error")
                    + "\n" + wrapper.optString("stack"));
        }
        return wrapper;
    }

    private void uploadPlayer(final String playerId, final String player) throws Exception {
        evaluateRaw("window.__ejsPlayer=''");
        final int chunkSize = 128 * 1024;
        for (int start = 0; start < player.length(); start += chunkSize) {
            final int end = Math.min(start + chunkSize, player.length());
            evaluateRaw("window.__ejsPlayer+=" + JSONObject.quote(player.substring(start, end)));
        }
        evaluateRaw("if(window.__ejsPlayer.length!==" + player.length()
                + "){throw new Error(window.__ejsPlayer.length)}");
        Log.i(TAG, "uploaded player=" + playerId + " chars=" + player.length());
        loadedPlayerId = playerId;
    }

    private void evaluateRaw(final String script) throws Exception {
        final String value = runtime.evaluateJavascriptBlocking(
                "(function(){try{" + script + ";return ''}catch(e){return String(e)}})()",
                TIMEOUT_MS, "V8 player upload");
        if (value != null && !"\"\"".equals(value)) {
            throw new ParsingException("Could not upload player to V8: " + value);
        }
    }

    private String fetchPlayer(final String playerId) throws IOException, AntiBotException {
        return DownloaderImpl.getInstance().get(String.format(PLAYER_URL, playerId))
                .responseBody();
    }

    private String fetchAndCachePlayer(final String playerId, final File playerFile)
            throws IOException, AntiBotException {
        final String playerCode = fetchPlayer(playerId);
        final File temporaryFile = new File(playerFile.getPath() + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temporaryFile)) {
            output.write(playerCode.getBytes(StandardCharsets.UTF_8));
        } catch (final IOException | RuntimeException e) {
            temporaryFile.delete();
            throw e;
        }
        if (!temporaryFile.renameTo(playerFile)) {
            temporaryFile.delete();
            throw new IOException("Could not replace cached YouTube player");
        }
        final File[] files = context.getFilesDir().listFiles();
        if (files != null) {
            for (final File file : files) {
                if (file.getName().startsWith(PLAYER_CACHE_PREFIX)
                        && !file.equals(playerFile)) {
                    file.delete();
                }
            }
        }
        return playerCode;
    }

    private static String readFile(final File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            final byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static YoutubeApiDecoder.BatchDecodeResult parseResult(final JSONObject wrapper,
                                                                    final boolean hasN,
                                                                    final boolean hasSig)
            throws Exception {
        final JSONObject result = wrapper.getJSONObject("result");
        if (!"result".equals(result.optString("type"))) {
            throw new ParsingException("Decoder returned " + result);
        }
        final Map<String, String> signatures = new HashMap<>();
        final Map<String, String> throttlingParameters = new HashMap<>();
        final JSONArray responses = result.getJSONArray("responses");
        for (int i = 0; i < responses.length(); i++) {
            final JSONObject response = responses.getJSONObject(i);
            if (!"result".equals(response.optString("type"))) {
                throw new ParsingException("Decoder response returned " + response);
            }
            final Map<String, String> destination = hasN && (i == 0 || !hasSig)
                    ? throttlingParameters : signatures;
            final JSONObject data = response.getJSONObject("data");
            final java.util.Iterator<String> keys = data.keys();
            while (keys.hasNext()) {
                final String key = keys.next();
                destination.put(key, data.getString(key));
            }
        }
        return new YoutubeApiDecoder.BatchDecodeResult(signatures, throttlingParameters);
    }

    private static JSONObject makeRequest(final String type, final List<String> values)
            throws Exception {
        return new JSONObject().put("type", type).put("challenges", new JSONArray(values));
    }

    private String loadAsset(final String path) {
        return runtime.loadAsset(path);
    }

}
