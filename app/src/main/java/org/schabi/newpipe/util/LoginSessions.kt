package org.schabi.newpipe.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.schabi.newpipe.App
import org.schabi.newpipe.R
import org.schabi.newpipe.SharedWebViewRuntime
import org.schabi.newpipe.extractor.plugin.PluginLogin
import org.schabi.newpipe.extractor.plugin.PluginManifest
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.plugin.AndroidPluginPreferences
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.youtube.LocalDomPoTokenProvider
import org.schabi.newpipe.youtube.checkYoutubeInitialAttestationChallenge

/**
 * Keeps cookie based logins alive. The cookies are a snapshot taken at login, while sites
 * rotate short lived session cookies in the browser. The WebView cookie store still holds the
 * real session, so loading the site in a hidden WebView lets the site rotate them, and the
 * fresh cookie header is written back. If the stored login cookie is missing from the WebView
 * store (restored backup, cleared WebView data), it is seeded from the stored cookies first, so
 * missing authentication cookies after the page load mean the site removed them. YouTube needs
 * LOGIN_INFO, a nonempty SAPISID-family cookie and an initial attestation challenge in the page.
 * Either failure has to happen [EXPIRY_THRESHOLD] times in a row before the account is logged out.
 */
object LoginSessions {

    private const val TAG = "LoginSessions"
    private const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val START_DELAY_MS = 15_000L
    private const val SETTLE_DELAY_MS = 5_000L
    private const val TIMEOUT_MS = 45_000L
    /** consecutive invalid session checks before the login counts as expired */
    private const val EXPIRY_THRESHOLD = 2
    private const val STATE_PREFS = "login_sessions"

    class Account(
        val name: String,
        val prefs: SharedPreferences,
        val cookiesKey: String,
        /** page loaded to let the site rotate its session cookies */
        val refreshUrl: String,
        /** url whose cookie header is stored, the same one the login screen stores */
        val cookieUrl: String,
        /** login cookie for accounts without a service-specific check */
        val loginCookie: String,
        /** urls whose WebView cookies make up the web session */
        val webUrls: List<String>,
        val userAgent: String? = null,
        val checkYoutubeAttestation: Boolean = false,
        /** extra state to clear when the login expires */
        val onExpired: (Context) -> Unit = {},
    ) {
        val stored: String? get() = prefs.getString(cookiesKey, null)
        fun isLoggedIn() = !stored.isNullOrEmpty()
        fun hasLoginCookies(header: String?) = if (checkYoutubeAttestation) {
            YoutubeParsingHelper.hasAuthenticationCookies(header)
        } else {
            hasCookie(header, loginCookie)
        }
        val missesKey get() = "misses_$name/$cookiesKey"
    }

    private fun defaultPrefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    @JvmStatic
    fun youtube(context: Context) = Account(
        "YouTube", defaultPrefs(context), context.getString(R.string.youtube_cookies_key),
        "https://www.youtube.com/", "https://www.youtube.com/", "LOGIN_INFO",
        listOf(
            "https://www.youtube.com/", "https://music.youtube.com/", "https://m.youtube.com/",
            "https://accounts.google.com/", "https://www.google.com/",
        ),
        SharedWebViewRuntime.getUserAgent(context),
        checkYoutubeAttestation = true,
    ) { ctx ->
        LocalDomPoTokenProvider.invalidate()
        App.reconcileYoutubePlayerClient(ctx)
    }

    @JvmStatic
    fun bilibili(context: Context) = Account(
        "BiliBili", defaultPrefs(context), context.getString(R.string.bilibili_cookies_key),
        "https://www.bilibili.com/", "https://www.bilibili.com/", "SESSDATA",
        listOf("https://www.bilibili.com/", "https://passport.bilibili.com/"),
    )

    @JvmStatic
    fun niconico(context: Context) = Account(
        "NicoNico", defaultPrefs(context), context.getString(R.string.niconico_cookies_key),
        "https://www.nicovideo.jp/", "https://www.nicovideo.jp/", "user_session",
        listOf("https://www.nicovideo.jp/", "https://account.nicovideo.jp/"),
    )

    fun plugin(context: Context, manifest: PluginManifest): Account? {
        val login = manifest.login ?: return null
        if (login.type != PluginLogin.Type.COOKIE) return null
        val url = requireNotNull(login.url)
        val cookie = requireNotNull(login.cookie)
        return Account(
            manifest.name,
            context.getSharedPreferences(
                AndroidPluginPreferences.fileName(manifest.pluginId), Context.MODE_PRIVATE
            ),
            login.key, url, url, cookie, listOf(url),
        )
    }

    private fun all(context: Context): List<Account> =
        listOf(youtube(context), bilibili(context), niconico(context)) +
            PluginManager.getLoadedManifests().mapNotNull { plugin(context, it) }

    /**
     * Called after an account's stored cookies were cleared by a logout. Also ends the web
     * session unless the user chose to keep it.
     */
    @JvmStatic
    fun onLogout(context: Context, account: Account) {
        state(context).edit { remove(account.missesKey) }
        val keep = defaultPrefs(context).getBoolean(
            context.getString(R.string.logout_keep_webview_session_key), false
        )
        if (!keep) {
            clearWebCookies(account.webUrls)
        }
    }

    /** Clears the stored cookies of every cookie account. The WebView cookies are cleared by the caller. */
    @JvmStatic
    fun logoutAll(context: Context) {
        state(context).edit { clear() }
        all(context).forEach { it.prefs.edit { putString(it.cookiesKey, "") } }
        LocalDomPoTokenProvider.invalidate()
        ServiceHelper.initServices(context)
        InfoCache.getInstance().clearCache()
        App.reconcileYoutubePlayerClient(context)
    }

    /** CookieManager can't remove by domain, so expire every cookie these urls see. */
    private fun clearWebCookies(urls: List<String>) {
        val manager = CookieManager.getInstance()
        for (url in urls) {
            val header = manager.getCookie(url) ?: continue
            val host = Uri.parse(url).host ?: continue
            val parent = host.split('.').takeLast(2).joinToString(".")
            val names = header.split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }
            for (name in names) {
                // host only cookies (including __Host-) need no Domain attribute
                for (domain in listOf(null, host, ".$parent")) {
                    val attrs = domain?.let { "; Domain=$it" } ?: ""
                    manager.setCookie(url, "$name=; Max-Age=0; Path=/; Secure$attrs")
                }
            }
        }
        manager.flush()
    }

    private fun state(context: Context) =
        context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)

    private fun cookieValue(header: String?, name: String) =
        header?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }

    /** put the stored cookies into the WebView store when it lacks the login cookie */
    private fun seed(account: Account) {
        val manager = CookieManager.getInstance()
        if (account.hasLoginCookies(manager.getCookie(account.cookieUrl))) return
        account.stored?.split(';')?.map { it.trim() }?.filter { it.contains('=') }?.forEach {
            manager.setCookie(account.cookieUrl, "$it; Path=/; Secure")
        }
        manager.flush()
    }

    private fun expire(context: Context, account: Account) {
        account.prefs.edit { putString(account.cookiesKey, "") }
        account.onExpired(context)
        ServiceHelper.initServices(context)
        InfoCache.getInstance().clearCache()
        Toast.makeText(
            context, context.getString(R.string.login_expired_toast, account.name),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun hasCookie(header: String?, name: String) =
        header?.split(';')?.any { it.trim().startsWith("$name=") } == true

    @JvmStatic
    fun scheduleRefresh(context: Context) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                refreshIfDue(app)
            } catch (e: Throwable) {
                // WebView may be missing or being updated
                Log.w(TAG, "Login refresh failed", e)
            }
        }, START_DELAY_MS)
    }

    private fun refreshIfDue(context: Context) {
        val prefs = defaultPrefs(context)
        val timeKey = context.getString(R.string.login_session_refresh_time_key)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(timeKey, 0) < REFRESH_INTERVAL_MS) {
            return
        }
        val accounts = all(context).filter { it.isLoggedIn() }
        if (accounts.isEmpty()) {
            return
        }
        refreshNext(context, ArrayDeque(accounts))
    }

    private fun refreshNext(context: Context, queue: ArrayDeque<Account>) {
        val account = queue.removeFirstOrNull()
        if (account == null) {
            // while an expiry is unconfirmed, check again on the next start instead of a day later
            val pending = state(context).all.values.any { (it as? Int ?: 0) > 0 }
            defaultPrefs(context).edit {
                putLong(
                    context.getString(R.string.login_session_refresh_time_key),
                    if (pending) 0 else System.currentTimeMillis()
                )
            }
            return
        }
        refresh(context, account) { refreshNext(context, queue) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun refresh(context: Context, account: Account, done: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val webView = WebView(context)
        var finished = false
        var evaluating = false

        fun finish() {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            webView.stopLoading()
            webView.destroy()
            done()
        }

        fun recordResult(cookies: String?, valid: Boolean, stored: String?) {
            if (finished) return
            // Ignore a result if the user changed accounts while checking.
            if (!account.isLoggedIn() || account.stored != stored) return finish()
            val states = state(context)
            if (valid) {
                CookieManager.getInstance().flush()
                states.edit { remove(account.missesKey) }
                if (cookies != account.stored) {
                    account.prefs.edit { putString(account.cookiesKey, cookies) }
                    ServiceHelper.initServices(context)
                }
            } else {
                val misses = states.getInt(account.missesKey, 0) + 1
                if (misses >= EXPIRY_THRESHOLD) {
                    states.edit { remove(account.missesKey) }
                    expire(context, account)
                } else {
                    states.edit { putInt(account.missesKey, misses) }
                }
            }
            finish()
        }

        fun evaluate() {
            if (finished) return
            if (!account.isLoggedIn()) return finish()
            val stored = account.stored
            val cookies = CookieManager.getInstance().getCookie(account.cookieUrl)
            if (!account.hasLoginCookies(cookies)) {
                recordResult(cookies, false, stored)
                return
            }
            if (!account.checkYoutubeAttestation) {
                recordResult(cookies, true, stored)
                return
            }
            webView.checkYoutubeInitialAttestationChallenge { result ->
                if (finished) return@checkYoutubeInitialAttestationChallenge
                result.fold(
                    onSuccess = { hasChallenge ->
                        val refreshedCookies = CookieManager.getInstance()
                            .getCookie(account.cookieUrl)
                        recordResult(
                            refreshedCookies,
                            account.hasLoginCookies(refreshedCookies) && hasChallenge,
                            stored,
                        )
                    },
                    onFailure = { error ->
                        Log.w(TAG, "YouTube attestation check failed", error)
                        finish()
                    },
                )
            }
        }

        handler.postDelayed({ finish() }, TIMEOUT_MS)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        account.userAgent?.let { webView.settings.userAgentString = it }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (evaluating) return
                evaluating = true
                // give the page scripts time to rotate the cookies
                handler.postDelayed({ evaluate() }, SETTLE_DELAY_MS)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                // offline or blocked: no conclusion about the session
                if (request.isForMainFrame) finish()
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                // server error or rate limit: no conclusion about the session
                if (request.isForMainFrame) finish()
            }
        }
        seed(account)
        webView.loadUrl(account.refreshUrl)
    }
}
