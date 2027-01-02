package org.schabi.newpipe;

import android.content.Context;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;
import com.grack.nanojson.JsonParserException;
import okhttp3.*;
import org.schabi.newpipe.error.ChallengeCookies;
import org.schabi.newpipe.extractor.downloader.CancellableCall;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.downloader.StreamingResponse;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.exceptions.AntiBotException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.services.bilibili.BilibiliService;
import org.schabi.newpipe.util.CookieUtils;
import org.schabi.newpipe.util.InfoCache;
import org.schabi.newpipe.util.TLSSocketFactoryCompat;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.schabi.newpipe.MainActivity.DEBUG;
import static org.schabi.newpipe.extractor.services.bilibili.BilibiliService.WWW_REFERER;

public final class DownloaderImpl extends Downloader {
    public static final String USER_AGENT
            = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0";
    public static final String YOUTUBE_RESTRICTED_MODE_COOKIE_KEY
            = "youtube_restricted_mode_key";
    public static final String YOUTUBE_RESTRICTED_MODE_COOKIE = "PREF=f2=8000000";
    public static final String YOUTUBE_DOMAIN = "youtube.com";

    private static final int MAX_DNS_RETRIES = 2;
    private static final long DNS_RETRY_DELAY_MS = 500L;

    /**
     * Name of a synthetic header carrying the page where the user can solve the challenge that
     * blocked a request, see {@link #BOT_CHECK_INTERCEPTOR}.
     */
    private static final String CHALLENGE_URL_HEADER = "X-PipePipe-Challenge";

    /**
     * YouTube answers an address it considers to be too busy with a redirect to its bot check page
     * instead of the requested document. Following that redirect chain ends in a failure about
     * too many follow-up requests after more than twenty requests which make the rate limit worse,
     * so the redirect is turned into a rate limit answer here instead. The bot check page is kept
     * in {@link #CHALLENGE_URL_HEADER}, as it is where the captcha can be solved: the requested
     * URL is often an API endpoint which shows no captcha when opened in a WebView.
     */
    private static final Interceptor BOT_CHECK_INTERCEPTOR = chain -> {
        final okhttp3.Response response = chain.proceed(chain.request());
        final String location = response.header("Location");
        final HttpUrl redirect = location == null ? null
                : response.request().url().resolve(location);
        final HttpUrl challengeUrl;
        if (isBotCheckUrl(redirect)) {
            challengeUrl = redirect;
        } else if (isBotCheckUrl(response.request().url())) {
            challengeUrl = response.request().url();
        } else {
            return response;
        }
        response.close();
        return new okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(429)
                .message("YouTube bot check")
                .header(CHALLENGE_URL_HEADER, challengeUrl.toString())
                .body(ResponseBody.create(null, new byte[0]))
                .build();
    };

    /**
     * Name of a synthetic header added to failed responses. It describes the connection a
     * request was sent over so that error reports show the address family, protocol and
     * proxy use without containing any address.
     */
    public static final String NETWORK_INFO_HEADER = "X-PipePipe-Net";

    private static final Interceptor NETWORK_INFO_INTERCEPTOR = chain -> {
        final okhttp3.Response response = chain.proceed(chain.request());
        if (response.code() < 400) {
            return response;
        }
        final Connection connection = chain.connection();
        final StringBuilder info = new StringBuilder();
        if (connection != null) {
            final Route route = connection.route();
            info.append(route.socketAddress().getAddress() instanceof java.net.Inet6Address
                    ? "ipv6" : "ipv4");
            info.append("; ").append(connection.protocol());
            info.append("; proxy=").append(route.proxy().type());
        }
        info.append("; cookie=").append(chain.request().header("Cookie") != null);
        return response.newBuilder().header(NETWORK_INFO_HEADER, info.toString()).build();
    };

    private static final ConnectionSpec STRONG_TLS_SPEC =
            new ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
                    .cipherSuites(
                            CipherSuite.TLS_AES_256_GCM_SHA384,
                            CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
                            CipherSuite.TLS_AES_128_GCM_SHA256,
                            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
                            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
                            CipherSuite.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
                            CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
                            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
                            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256
                    )
                    .build();

    private static final class OriginHostTag {
        final String host;
        OriginHostTag(final String host) {
            this.host = host;
        }
    }

    private static boolean isPrivateOrBogonAddress(@NonNull final InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        final byte[] raw = addr.getAddress();
        if (addr instanceof Inet4Address && raw.length == 4) {
            final int b0 = raw[0] & 0xFF;
            final int b1 = raw[1] & 0xFF;
            final int b2 = raw[2] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 192.0.0.0/24, 198.18.0.0/15, 240.0.0.0/4
            if (b0 == 0 || (b0 == 100 && (b1 & 0xC0) == 64)
                    || (b0 == 192 && b1 == 0 && b2 == 0)
                    || (b0 == 198 && (b1 & 0xFE) == 18)
                    || b0 >= 240) {
                return true;
            }
        } else if (addr instanceof Inet6Address && raw.length == 16) {
            final int b0 = raw[0] & 0xFF;
            // fc00::/7 (Unique Local Address)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }

    public static final int MAX_HARDENED_REDIRECTS = 10;

    private static final Dns PUBLIC_DNS = hostname -> {
        final List<InetAddress> resolved = Dns.SYSTEM.lookup(hostname);
        final List<InetAddress> safe = new ArrayList<>(resolved.size());
        for (final InetAddress addr : resolved) {
            if (!isPrivateOrBogonAddress(addr)) {
                safe.add(addr);
            }
        }
        if (safe.isEmpty()) {
            throw new UnknownHostException("Blocked private or bogon address for host: " + hostname);
        }
        return safe;
    };

    @Nullable
    private static String registrableDomain(@NonNull final String host) {
        final String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        try {
            return new HttpUrl.Builder()
                    .scheme("https")
                    .host(normalized)
                    .build()
                    .topPrivateDomain();
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    public static boolean sameRegistrableSite(@NonNull final String a, @NonNull final String b) {
        final String la = a.trim().toLowerCase(Locale.ROOT);
        final String lb = b.trim().toLowerCase(Locale.ROOT);
        if (la.isEmpty() || lb.isEmpty()) {
            return false;
        }
        if (la.equals(lb)) {
            return true;
        }
        final String domainA = registrableDomain(la);
        final String domainB = registrableDomain(lb);
        return domainA != null && domainA.equals(domainB);
    }

    private static boolean isSensitiveRedirectHeader(@NonNull final String headerName) {
        return "Cookie".equalsIgnoreCase(headerName)
                || "Authorization".equalsIgnoreCase(headerName)
                || "Proxy-Authorization".equalsIgnoreCase(headerName);
    }

    private static boolean isRedirectStatusCode(final int statusCode) {
        return statusCode == HttpURLConnection.HTTP_MULT_CHOICE
                || statusCode == HttpURLConnection.HTTP_MOVED_PERM
                || statusCode == HttpURLConnection.HTTP_MOVED_TEMP
                || statusCode == HttpURLConnection.HTTP_SEE_OTHER
                || statusCode == 307
                || statusCode == 308;
    }

    public static void validatePublicHttpsUrl(@NonNull final URL url) throws IOException {
        if (!"https".equalsIgnoreCase(url.getProtocol())) {
            throw new IOException("Blocked non-HTTPS URL scheme: " + url.getProtocol());
        }
        final String host = url.getHost();
        if (host == null || host.isEmpty()) {
            throw new IOException("Blocked HTTPS URL with empty host");
        }
        final InetAddress[] resolved = InetAddress.getAllByName(host);
        if (resolved == null || resolved.length == 0) {
            throw new UnknownHostException("Unable to resolve host: " + host);
        }
        for (final InetAddress addr : resolved) {
            if (isPrivateOrBogonAddress(addr)) {
                throw new UnknownHostException(
                        "Blocked private or bogon address for host: " + host);
            }
        }
    }

    /**
     * Synchronous (no-DNS) check suitable for WebView URL filtering on the main thread.
     * Enforces HTTPS and rejects localhost/internal hostnames as well as private, loopback,
     * link-local, ULA, CGNAT, multicast, and bogon IP literals.
     */
    public static boolean isPublicHttpsUrlSyntax(@Nullable final String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        final HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || !parsed.isHttps()) {
            return false;
        }
        String host = parsed.host().toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty()
                || "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")
                || host.endsWith(".home.arpa")) {
            return false;
        }
        final byte[] ipv4Bytes = parseWhatwgIpv4(host);
        if (ipv4Bytes != null) {
            try {
                return !isPrivateOrBogonAddress(InetAddress.getByAddress(ipv4Bytes));
            } catch (final UnknownHostException e) {
                return false;
            }
        }
        if (host.indexOf(':') >= 0) {
            final String bareIpv6 = host.startsWith("[") && host.endsWith("]")
                    ? host.substring(1, host.length() - 1) : host;
            final int zoneIdx = bareIpv6.indexOf('%');
            final String cleanIpv6 = zoneIdx >= 0 ? bareIpv6.substring(0, zoneIdx) : bareIpv6;
            if (cleanIpv6.isEmpty()) {
                return false;
            }
            try {
                return !isPrivateOrBogonAddress(InetAddress.getByName(cleanIpv6));
            } catch (final UnknownHostException e) {
                return false;
            }
        }
        final int lastDot = host.lastIndexOf('.');
        if (lastDot <= 0 || lastDot == host.length() - 1) {
            return false;
        }
        // RFC 1123 / WHATWG URL Standard: public TLDs cannot start with a digit
        // (blocks malformed/overflowed numeric or hex/octal IPv4 shorthand forms).
        final char tldFirst = host.charAt(lastDot + 1);
        return tldFirst < '0' || tldFirst > '9';
    }

    /**
     * Parses canonical or shorthand WHATWG / POSIX inet_aton IPv4 forms (1 to 4 parts in
     * decimal, octal, or 0x-hex) without performing any DNS lookup.
     */
    @Nullable
    private static byte[] parseWhatwgIpv4(@NonNull final String host) {
        final String[] parts = host.split("\\.", -1);
        if (parts.length == 0 || parts.length > 4) {
            return null;
        }
        final long[] values = new long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            final long parsed = parseIpv4Part(parts[i]);
            if (parsed < 0) {
                return null;
            }
            values[i] = parsed;
        }
        for (int i = 0; i < parts.length - 1; i++) {
            if (values[i] > 255L) {
                return null;
            }
        }
        final int shiftBits = 8 * (4 - parts.length);
        final long maxLast = (1L << (shiftBits + 8)) - 1L;
        if (values[parts.length - 1] > maxLast) {
            return null;
        }
        long ipv4 = values[parts.length - 1];
        for (int i = 0; i < parts.length - 1; i++) {
            ipv4 |= values[i] << (8 * (3 - i));
        }
        return new byte[]{
                (byte) ((ipv4 >>> 24) & 0xFF),
                (byte) ((ipv4 >>> 16) & 0xFF),
                (byte) ((ipv4 >>> 8) & 0xFF),
                (byte) (ipv4 & 0xFF)
        };
    }

    private static long parseIpv4Part(@NonNull final String part) {
        if (part.isEmpty() || part.length() > 16) {
            return -1L;
        }
        final int radix;
        final String digits;
        if (part.startsWith("0x") || part.startsWith("0X")) {
            radix = 16;
            digits = part.substring(2);
            if (digits.isEmpty()) {
                return -1L;
            }
        } else if (part.length() > 1 && part.startsWith("0")) {
            radix = 8;
            digits = part.substring(1);
        } else {
            radix = 10;
            digits = part;
        }
        long value = 0L;
        for (int i = 0; i < digits.length(); i++) {
            final int digit = Character.digit(digits.charAt(i), radix);
            if (digit < 0) {
                return -1L;
            }
            value = value * radix + digit;
            if (value > 0xFFFFFFFFL) {
                return -1L;
            }
        }
        return value;
    }

    @Nullable
    private static SSLSocketFactory getHardenedSslSocketFactory() {
        try {
            return TLSSocketFactoryCompat.getInstance();
        } catch (final KeyManagementException | NoSuchAlgorithmException e) {
            if (DEBUG) {
                e.printStackTrace();
            }
            return null;
        }
    }

    @NonNull
    public static HttpURLConnection openHardenedConnection(
            @NonNull final URL initialUrl,
            @NonNull final String initialMethod,
            @Nullable final Map<String, String> headers,
            final int connectTimeoutMs,
            final int readTimeoutMs) throws IOException {
        return openHardenedConnection(
                initialUrl,
                initialMethod,
                headers,
                null,
                connectTimeoutMs,
                readTimeoutMs,
                false);
    }

    @NonNull
    public static HttpURLConnection openHardenedConnection(
            @NonNull final URL initialUrl,
            @NonNull final String initialMethod,
            @Nullable final Map<String, String> headers,
            @Nullable final byte[] requestBody,
            final int connectTimeoutMs,
            final int readTimeoutMs,
            final boolean keepPostFor302Redirects) throws IOException {
        URL currentUrl = initialUrl;
        String currentMethod = initialMethod;
        byte[] currentBody = requestBody;
        final String originHost = initialUrl.getHost();
        final SSLSocketFactory tlsFactory = getHardenedSslSocketFactory();

        for (int redirectCount = 0; redirectCount <= MAX_HARDENED_REDIRECTS; redirectCount++) {
            validatePublicHttpsUrl(currentUrl);
            final HttpURLConnection conn = (HttpURLConnection) currentUrl.openConnection();
            boolean handedOff = false;
            try {
                if (conn instanceof HttpsURLConnection && tlsFactory != null) {
                    ((HttpsURLConnection) conn).setSSLSocketFactory(tlsFactory);
                }
                conn.setInstanceFollowRedirects(false);
                if (connectTimeoutMs >= 0) {
                    conn.setConnectTimeout(connectTimeoutMs);
                }
                if (readTimeoutMs >= 0) {
                    conn.setReadTimeout(readTimeoutMs);
                }
                final boolean crossSite = originHost != null
                        && !sameRegistrableSite(originHost, currentUrl.getHost());
                if (headers != null) {
                    for (final Map.Entry<String, String> entry : headers.entrySet()) {
                        final String name = entry.getKey();
                        final String value = entry.getValue();
                        if (name == null || value == null) {
                            continue;
                        }
                        if (crossSite && isSensitiveRedirectHeader(name)) {
                            continue;
                        }
                        conn.setRequestProperty(name, value);
                    }
                }
                conn.setRequestMethod(currentMethod);
                if (currentBody != null) {
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(currentBody.length);
                    conn.connect();
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(currentBody);
                    }
                } else {
                    conn.connect();
                }

                final int responseCode = conn.getResponseCode();
                if (!isRedirectStatusCode(responseCode)) {
                    handedOff = true;
                    return conn;
                }

                final String location = conn.getHeaderField("Location");
                if (location == null || location.isEmpty()) {
                    throw new IOException("Redirect HTTP " + responseCode + " missing Location header");
                }
                if (redirectCount == MAX_HARDENED_REDIRECTS) {
                    throw new NoRouteToHostException("Too many redirects: " + (redirectCount + 1));
                }
                final URL nextUrl = new URL(currentUrl, location);
                if (!"https".equalsIgnoreCase(nextUrl.getProtocol())) {
                    throw new IOException("Blocked non-HTTPS redirect to " + nextUrl.getProtocol());
                }
                if ("POST".equalsIgnoreCase(currentMethod)) {
                    final boolean keepPost = responseCode == 307 || responseCode == 308
                            || (keepPostFor302Redirects
                                    && responseCode == HttpURLConnection.HTTP_MOVED_TEMP);
                    if (!keepPost) {
                        currentMethod = "GET";
                        currentBody = null;
                    }
                }
                currentUrl = nextUrl;
            } finally {
                if (!handedOff) {
                    conn.disconnect();
                }
            }
        }
        throw new NoRouteToHostException("Too many redirects");
    }

    private static final Interceptor ORIGIN_TAG_INTERCEPTOR = chain -> {
        final okhttp3.Request req = chain.request();
        if (!req.url().isHttps()) {
            throw new IOException("Blocked cleartext HTTP request to " + req.url().host());
        }
        final okhttp3.Request tagged = req.newBuilder()
                .tag(OriginHostTag.class, new OriginHostTag(req.url().host()))
                .build();
        return chain.proceed(tagged);
    };

    private static final Interceptor CROSS_ORIGIN_AUTH_STRIP_INTERCEPTOR = chain -> {
        okhttp3.Request req = chain.request();
        if (!req.url().isHttps()) {
            throw new IOException("Blocked cleartext HTTP redirect to " + req.url().host());
        }
        final OriginHostTag origin = req.tag(OriginHostTag.class);
        if (origin != null && !sameRegistrableSite(origin.host, req.url().host())) {
            req = req.newBuilder()
                    .removeHeader("Authorization")
                    .removeHeader("Cookie")
                    .removeHeader("Proxy-Authorization")
                    .build();
        }
        return chain.proceed(req);
    };

    private static DownloaderImpl instance;
    private final Map<String, String> mCookies;
    private final OkHttpClient client;
    private Integer customTimeout;
    @Nullable
    private volatile YoutubePlayerResponseCache youtubePlayerResponseCache;

    private DownloaderImpl(final OkHttpClient.Builder builder) {
        enableModernTLS(builder);
        this.client = builder
                .dns(PUBLIC_DNS)
                .followSslRedirects(false)
                .addInterceptor(ORIGIN_TAG_INTERCEPTOR)
                .addNetworkInterceptor(CROSS_ORIGIN_AUTH_STRIP_INTERCEPTOR)
                .addNetworkInterceptor(BOT_CHECK_INTERCEPTOR)
                .addNetworkInterceptor(NETWORK_INFO_INTERCEPTOR)
                .readTimeout(30, TimeUnit.SECONDS)
//                .cache(new Cache(new File(context.getExternalCacheDir(), "okhttp"),
//                        16 * 1024 * 1024))
                .build();
        this.mCookies = new HashMap<>();
    }

    /**
     * It's recommended to call exactly once in the entire lifetime of the application.
     *
     * @param builder if null, default builder will be used
     * @return a new instance of {@link DownloaderImpl}
     */
    public static DownloaderImpl init(@Nullable final OkHttpClient.Builder builder) {
        instance = new DownloaderImpl(
                builder != null ? builder : new OkHttpClient.Builder());
        return instance;
    }

    public static DownloaderImpl getInstance() {
        return instance;
    }

    private static boolean isBotCheckUrl(@Nullable final HttpUrl url) {
        if (url == null) {
            return false;
        }
        final String host = url.host();
        return ("google.com".equals(host) || host.endsWith(".google.com"))
                && url.encodedPath().startsWith("/sorry");
    }

    public OkHttpClient getClient() {
        return client;
    }

    /**
     * Enable a persistent player-response cache for playback benchmarks. A missing response is
     * fetched and stored; existing entries are only overwritten when {@code replace} is true.
     */
    public void configureYoutubePlayerResponseCacheForBenchmark(
            @Nullable final File directory, final boolean replace) {
        youtubePlayerResponseCache = directory == null
                ? null : new YoutubePlayerResponseCache(directory, replace);
    }

    public DownloaderImpl setCustomTimeout(final Integer value) {
        this.customTimeout = value;
        return this;
    }

    /**
     * Enable TLS 1.2 and 1.1 on Android Kitkat. This function is mostly taken
     * from the documentation of OkHttpClient.Builder.sslSocketFactory(_,_).
     * <p>
     * If there is an error, the function will safely fall back to doing nothing
     * and printing the error to the console.
     * </p>
     *
     * @param builder The HTTPClient Builder on which TLS is enabled on (will be modified in-place)
     */
    private static void enableModernTLS(final OkHttpClient.Builder builder) {
        try {
            final TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trustManagerFactory.init((KeyStore) null);
            final TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
            if (trustManagers.length != 1 || !(trustManagers[0] instanceof X509TrustManager)) {
                throw new IllegalStateException("Unexpected default trust managers:"
                        + Arrays.toString(trustManagers));
            }
            final X509TrustManager trustManager = (X509TrustManager) trustManagers[0];
            final SSLSocketFactory sslSocketFactory = TLSSocketFactoryCompat.getInstance();

            builder.sslSocketFactory(sslSocketFactory, trustManager);
            builder.connectionSpecs(Collections.singletonList(STRONG_TLS_SPEC));
        } catch (final KeyManagementException | NoSuchAlgorithmException | KeyStoreException e) {
            if (DEBUG) {
                e.printStackTrace();
            }
        }
    }

    public String getCookies(final String url) {
        final List<String> resultCookies = new ArrayList<>();
        if (isYoutubeUrl(url)) {
            final String youtubeCookie = getCookie(YOUTUBE_RESTRICTED_MODE_COOKIE_KEY);
            if (youtubeCookie != null) {
                resultCookies.add(youtubeCookie);
            }
        }
        // cookies of a solved challenge, only sent back to the domain that issued them
        final String challengeCookies = ChallengeCookies.get(url);
        if (challengeCookies != null) {
            resultCookies.add(challengeCookies);
        }
        return CookieUtils.concatCookies(resultCookies);
    }

    private static boolean isYoutubeUrl(final String url) {
        final HttpUrl httpUrl = HttpUrl.parse(url);
        if (httpUrl == null) {
            return false;
        }
        final String host = httpUrl.host();
        return host.equals(YOUTUBE_DOMAIN) || host.endsWith("." + YOUTUBE_DOMAIN);
    }

    /**
     * @return the anti-bot block reported by {@code response}, or null if it was not blocked.
     * Only blocks with a page where the user can solve the challenge are reported as
     * {@link ReCaptchaException}: Google's bot check and Cloudflare challenges. Any other rate
     * limit can only be waited out or avoided by switching networks.
     */
    @Nullable
    private static AntiBotException getBlock(@NonNull final okhttp3.Response response,
                                             @NonNull final String url) {
        final String challengeUrl = response.header(CHALLENGE_URL_HEADER);
        if (challengeUrl != null) {
            return new ReCaptchaException(-1, "Bot check requested", url, challengeUrl);
        }
        if ("challenge".equalsIgnoreCase(response.header("cf-mitigated"))) {
            // a WebView can only GET, and the clearance cookie is valid for the whole site
            final HttpUrl requestUrl = response.request().url();
            return new ReCaptchaException(-1, "Cloudflare challenge requested", url,
                    "GET".equals(response.request().method())
                            ? requestUrl.toString() : requestUrl.resolve("/").toString());
        }
        if (response.code() == 429) {
            return new AntiBotException(-1, "Rate limited (HTTP 429)", url, null);
        }
        return null;
    }

    /**
     * Sets the default User-Agent and cookies and then the request specific {@code headers},
     * which override the defaults. Cookies of a solved challenge are added to a Cookie header
     * given by the extractor as well, as the challenge stays unsolved for requests without them.
     */
    private void applyHeaders(@NonNull final okhttp3.Request.Builder requestBuilder,
                              @NonNull final String url,
                              @NonNull final Map<String, List<String>> headers) {
        boolean hasUserAgent = false;
        String requestCookies = null;
        for (final Map.Entry<String, List<String>> pair : headers.entrySet()) {
            final String headerName = pair.getKey();
            final List<String> headerValueList = pair.getValue();
            if ("Cookie".equalsIgnoreCase(headerName)) {
                if (!headerValueList.isEmpty()) {
                    requestCookies = TextUtils.join("; ", headerValueList);
                }
                continue;
            }
            if ("User-Agent".equalsIgnoreCase(headerName)) {
                hasUserAgent = true;
            }
            if (headerValueList.size() > 1) {
                requestBuilder.removeHeader(headerName);
                for (final String headerValue : headerValueList) {
                    requestBuilder.addHeader(headerName, headerValue);
                }
            } else if (headerValueList.size() == 1) {
                requestBuilder.header(headerName, headerValueList.get(0));
            }
        }
        if (!hasUserAgent) {
            requestBuilder.header("User-Agent", USER_AGENT);
        }

        final String cookies = requestCookies == null
                ? getCookies(url) : addChallengeCookies(url, requestCookies);
        if (!cookies.isEmpty()) {
            requestBuilder.header("Cookie", cookies);
        }
    }

    /**
     * @return {@code requestCookies} followed by the cookies of a solved challenge for
     * {@code url} which they do not set themselves
     */
    @NonNull
    private static String addChallengeCookies(@NonNull final String url,
                                              @NonNull final String requestCookies) {
        final String challengeCookies = ChallengeCookies.get(url);
        if (challengeCookies == null) {
            return requestCookies;
        }
        final Set<String> names = CookieUtils.parseCookieHeader(requestCookies).keySet();
        final StringBuilder builder = new StringBuilder(requestCookies.trim());
        for (final String pair : challengeCookies.split(";")) {
            final String trimmed = pair.trim();
            final int separator = trimmed.indexOf('=');
            if (separator <= 0 || names.contains(trimmed.substring(0, separator).trim())) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(trimmed);
        }
        return builder.toString();
    }

    public String getCookie(final String key) {
        return mCookies.get(key);
    }

    public void setCookie(final String key, final String cookie) {
        mCookies.put(key, cookie);
    }

    public void removeCookie(final String key) {
        mCookies.remove(key);
    }

    public void updateYoutubeRestrictedModeCookies(final Context context) {
        final boolean restrictedModeEnabled = false;
        updateYoutubeRestrictedModeCookies(restrictedModeEnabled);
    }

    public void updateYoutubeRestrictedModeCookies(final boolean youtubeRestrictedModeEnabled) {
        if (youtubeRestrictedModeEnabled) {
            setCookie(YOUTUBE_RESTRICTED_MODE_COOKIE_KEY,
                    YOUTUBE_RESTRICTED_MODE_COOKIE);
        } else {
            removeCookie(YOUTUBE_RESTRICTED_MODE_COOKIE_KEY);
        }
        InfoCache.getInstance().clearCache();
    }

    /**
     * Get the size of the content that the url is pointing by firing a HEAD request.
     *
     * @param url an url pointing to the content
     * @return the size of the content, in bytes
     */
    public long getContentLength(final String url) throws IOException {
        try {
            final boolean isBilibili = BilibiliService.isBiliBiliDownloadUrl(url);
            final Map<String, List<String>> bilibiliHeaders = isBilibili ? BilibiliService.getUserAgentHeaders(WWW_REFERER) : null;
            final Response response = head(url, bilibiliHeaders);
            if (isBilibili && response.responseCode() >= 400) {
                // some Bilibili edge nodes do not implement HEAD,
                // fall back to a single byte range GET probe
                return getContentLengthViaRangeProbe(url, bilibiliHeaders);
            }
            return Long.parseLong(response.getHeader("Content-Length"));
        } catch (final NumberFormatException e) {
            throw new IOException("Invalid content length", e);
        } catch (final AntiBotException e) {
            throw new IOException(e);
        }
    }

    private long getContentLengthViaRangeProbe(final String url,
                                               @Nullable final Map<String, List<String>> headers)
            throws IOException, AntiBotException {
        final Map<String, List<String>> probeHeaders = new LinkedHashMap<>(headers);
        probeHeaders.put("Range", Collections.singletonList("bytes=0-0"));
        final Response response = get(url, probeHeaders);
        final String contentRange = response.getHeader("Content-Range");
        if (response.responseCode() == 206 && contentRange != null && contentRange.contains("/")) {
            return Long.parseLong(contentRange.substring(contentRange.lastIndexOf('/') + 1).trim());
        }
        return Long.parseLong(response.getHeader("Content-Length"));
    }

    @Override
    public Response execute(@NonNull final Request request)
            throws IOException, AntiBotException {
        final String httpMethod = request.httpMethod();
        final String url = request.url();
        final Map<String, List<String>> headers = request.headers();
        final byte[] dataToSend = request.dataToSend();

        RequestBody requestBody = null;
        if (dataToSend != null) {
            requestBody = RequestBody.create(null, dataToSend);
        } else if (httpMethod.equals("POST")) {
            requestBody = RequestBody.create(null, "");
        }

        final okhttp3.Request.Builder requestBuilder = new okhttp3.Request.Builder()
                .method(httpMethod, requestBody).url(url);
        applyHeaders(requestBuilder, url, headers);

        OkHttpClient tmpClient = client;
        okhttp3.Response response = null;

        if (url.contains("pipepipe.dev") || customTimeout != null || !request.followRedirects()) {
            final OkHttpClient.Builder builder = client.newBuilder()
                    .followRedirects(request.followRedirects())
                    .followSslRedirects(false);
            if (url.contains("pipepipe.dev")) {
                builder.readTimeout(30, TimeUnit.SECONDS);
            } else if (customTimeout != null) {
                builder.readTimeout(customTimeout, TimeUnit.SECONDS);
            }
            tmpClient = builder.build();
        }

        int maxRetries = MAX_DNS_RETRIES;
        int retryCount = 0;

        while (retryCount <= maxRetries && response == null) {
            try {
                response = tmpClient.newCall(requestBuilder.build()).execute();
            } catch (UnknownHostException e) {
                retryCount++;
                if (retryCount <= maxRetries) {
                    System.err.println("DNS lookup failed. Retrying (attempt " + retryCount + ")...");
                    try {
                        Thread.sleep(DNS_RETRY_DELAY_MS); // Wait before retrying (optional)
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt(); // Preserve interrupt status
                        break; // Exit retry loop if interrupted
                    }
                } else {
                    System.err.println("DNS lookup failed after multiple retries.");
                    throw e;
                }
            }
        }

        if(response == null) {
            throw new IOException("Failed to execute request. We retried " + retryCount + " times.");
        }


        final AntiBotException block = getBlock(response, url);
        if (block != null) {
            response.close();
            throw block;
        }

        final ResponseBody body = response.body();
        String responseBodyToReturn = null;
        byte[] rawBodyBytes = null;

        try {
            if (body != null) {
                rawBodyBytes = body.bytes(); // Read the raw bytes from the response body
                responseBodyToReturn = new String(rawBodyBytes, StandardCharsets.UTF_8); // Convert bytes to string
                // The body is closed after body.bytes() is called.
            }
        } finally {
            if (body != null) {
                body.close(); // Ensure the body is closed even if bytes() throws an IOException
            }
        }

        final String latestUrl = response.request().url().toString();
        return new Response(response.code(), response.message(), response.headers().toMultimap(),
                responseBodyToReturn, rawBodyBytes, latestUrl);
    }

    /**
     * Streaming POST: returns the body as a stream (okhttp {@code byteStream()}) instead of reading
     * it whole, so a large SABR media batch (50-150MB at 4K) is not buffered into one byte[] (that
     * was OOM-ing the 512MB heap). Mirrors execute()'s request building; caller closes the result.
     */
    @Override
    public StreamingResponse getStreaming(final String url,
                                          @Nullable final Map<String, List<String>> headers,
                                          @Nullable final Localization localization)
            throws IOException, AntiBotException {
        return executeStreaming(Request.newBuilder().get(url).headers(headers)
                .localization(localization).build());
    }

    @Override
    public StreamingResponse getStreaming(final String url,
                                          @Nullable final Map<String, List<String>> headers,
                                          @Nullable final Localization localization,
                                          final long timeoutMs)
            throws IOException, AntiBotException {
        final long boundedTimeoutMs = Math.max(1, timeoutMs);
        final OkHttpClient boundedClient = client.newBuilder()
                .callTimeout(boundedTimeoutMs, TimeUnit.MILLISECONDS)
                .connectTimeout(boundedTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(boundedTimeoutMs, TimeUnit.MILLISECONDS)
                .build();
        return executeStreaming(Request.newBuilder().get(url).headers(headers)
                .localization(localization).build(), boundedClient);
    }

    @Override
    public StreamingResponse postStreaming(final String url,
                                           @Nullable final Map<String, List<String>> headers,
                                           @Nullable final byte[] dataToSend,
                                           @Nullable final Localization localization)
            throws IOException, AntiBotException {
        return executeStreaming(Request.newBuilder().post(url, dataToSend).headers(headers)
                .localization(localization).build());
    }

    private StreamingResponse executeStreaming(@NonNull final Request request)
            throws IOException, AntiBotException {
        return executeStreaming(request, client);
    }

    private StreamingResponse executeStreaming(@NonNull final Request request,
                                                @NonNull final OkHttpClient requestClient)
            throws IOException, AntiBotException {
        final String url = request.url();
        final Map<String, List<String>> headers = request.headers();
        final byte[] data = request.dataToSend();
        final RequestBody requestBody = data == null
                ? ("POST".equals(request.httpMethod()) ? RequestBody.create(null, new byte[0]) : null)
                : RequestBody.create(null, data);
        final okhttp3.Request.Builder requestBuilder = new okhttp3.Request.Builder()
                .method(request.httpMethod(), requestBody).url(url);
        applyHeaders(requestBuilder, url, headers);
        okhttp3.Response response = null;
        int dnsRetryCount = 0;
        while (response == null) {
            try {
                response = requestClient.newCall(requestBuilder.build()).execute();
            } catch (final UnknownHostException e) {
                dnsRetryCount++;
                if (dnsRetryCount > MAX_DNS_RETRIES) {
                    throw e;
                }
                try {
                    Thread.sleep(DNS_RETRY_DELAY_MS);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        final AntiBotException block = getBlock(response, url);
        if (block != null) {
            response.close();
            throw block;
        }
        final ResponseBody body = response.body();
        final InputStream stream = body == null
                ? new ByteArrayInputStream(new byte[0]) : body.byteStream();
        // StreamingResponse.close() closes this stream -> closes the okhttp body + connection.
        return new StreamingResponse(response.code(), response.headers().toMultimap(), stream);
    }

    public CancellableCall executeAsync(@NonNull final Request request, @NonNull final Downloader.AsyncCallback callback) {
        final String httpMethod = request.httpMethod();
        final String url = request.url();
        final Map<String, List<String>> headers = request.headers();
        final byte[] dataToSend = request.dataToSend();

        RequestBody requestBody = null;
        if (dataToSend != null) {
            requestBody = RequestBody.create(null, dataToSend);
        }

        final okhttp3.Request.Builder requestBuilder = new okhttp3.Request.Builder()
                .method(httpMethod, requestBody).url(url);
        applyHeaders(requestBuilder, url, headers);

        OkHttpClient tmpClient = client;
        if (customTimeout != null || !request.followRedirects()) {
            final OkHttpClient.Builder builder = client.newBuilder()
                    .followRedirects(request.followRedirects())
                    .followSslRedirects(false);
            if (customTimeout != null) {
                builder.readTimeout(customTimeout, TimeUnit.SECONDS);
            }
            tmpClient = builder.build();
        }

        final Call call = tmpClient.newCall(requestBuilder.build());
        // A DNS retry replaces the okhttp call, so cancel() must reach the current one.
        final AtomicReference<Call> currentCall = new AtomicReference<>(call);
        final CancellableCall cancellableCall = new CancellableCall(call) {
            private volatile boolean cancelled = false;

            @Override
            public void cancel() {
                cancelled = true;
                currentCall.get().cancel();
            }

            @Override
            public boolean isCancelled() {
                return cancelled || currentCall.get().isCanceled();
            }
        };
        final YoutubePlayerResponseCache responseCache = youtubePlayerResponseCache;
        if (responseCache != null && responseCache.handles(url)) {
            final byte[] cachedBody = responseCache.read(url, headers, dataToSend);
            if (cachedBody != null) {
                try {
                    callback.onSuccess(new Response(200, "OK", Collections.emptyMap(),
                            new String(cachedBody, StandardCharsets.UTF_8), cachedBody, url));
                } catch (final Exception e) {
                    callback.onError(e);
                } finally {
                    cancellableCall.setFinished();
                }
                return cancellableCall;
            }
        }
        call.enqueue(new Callback() {
            private int dnsRetryCount = 0;

            @Override
            public void onFailure(Call call, IOException e) {
                if (e instanceof UnknownHostException && dnsRetryCount < MAX_DNS_RETRIES
                        && !cancellableCall.isCancelled()) {
                    dnsRetryCount++;
                    try {
                        Thread.sleep(DNS_RETRY_DELAY_MS);
                        final Call retry = call.clone();
                        currentCall.set(retry);
                        if (cancellableCall.isCancelled()) {
                            retry.cancel();
                        }
                        retry.enqueue(this);
                        return;
                    } catch (final InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                try {
                    callback.onError(e);
                } finally {
                    cancellableCall.setFinished();
                }
            }

            @Override
            public void onResponse(Call call, okhttp3.Response response) throws IOException {
                try {
                    final AntiBotException block = getBlock(response, url);
                    if (block != null) {
                        callback.onError(block);
                        return;
                    }

                    ResponseBody body = response.body();
                    String responseBodyToReturn = null;
                    byte[] rawBodyBytes = null;

                    if (body != null) {
                        // OkHttp does not call onFailure once it has delivered the headers.
                        try {
                            rawBodyBytes = body.bytes();
                        } catch (final IOException e) {
                            callback.onError(e);
                            return;
                        }
                        responseBodyToReturn = new String(rawBodyBytes, StandardCharsets.UTF_8);
                    }

                    if (responseCache != null && responseCache.handles(url)
                            && response.isSuccessful() && rawBodyBytes != null) {
                        responseCache.write(url, headers, dataToSend, rawBodyBytes);
                    }

                    String latestUrl = response.request().url().toString();
                    Response newPipeResponse = new Response(response.code(), response.message(),
                            response.headers().toMultimap(), responseBodyToReturn, rawBodyBytes, latestUrl);

                    callback.onSuccess(newPipeResponse);
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    response.close();
                    cancellableCall.setFinished();
                }
            }
        });
        return cancellableCall;
    }
}
