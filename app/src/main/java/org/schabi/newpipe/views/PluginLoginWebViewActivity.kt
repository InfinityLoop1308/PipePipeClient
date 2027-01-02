package org.schabi.newpipe.views

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.plugin.PluginLogin
import org.schabi.newpipe.plugin.AndroidPluginPreferences
import org.schabi.newpipe.plugin.PluginManager
import java.util.Locale

/**
 * Cookie based web login for a plugin that declares `login` in plugin.json. The cookie
 * header is stored in the plugin's preferences, where the plugin reads it.
 */
class PluginLoginWebViewActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var cookieManager: CookieManager? = null
    private var usesIsolatedProfile: Boolean = false

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manifest = PluginManager.getLoadedManifest(intent.getIntExtra(EXTRA_SERVICE_ID, -1))
        val login = manifest?.login
        val loginUrl = login?.url
        val loginCookie = login?.cookie
        val allowedDomain = resolveAllowedPluginDomain(loginUrl)
        if (manifest == null || login?.type != PluginLogin.Type.COOKIE ||
            loginUrl == null || loginCookie == null || allowedDomain == null
        ) {
            finish()
            return
        }
        setContentView(R.layout.login_webview)

        val view = findViewById<WebView>(R.id.login_webview)
        webView = view

        // Isolate plugin login cookies from built-in WebView sessions (YouTube/BiliBili/etc.).
        // Must be configured before touching WebSettings or loading any URL.
        val profileName = buildProfileName(manifest.pluginId)
        val activeCookieManager: CookieManager
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            WebViewCompat.setProfile(view, profileName)
            activeCookieManager = ProfileStore.getInstance()
                .getOrCreateProfile(profileName).cookieManager
            usesIsolatedProfile = true
        } else {
            activeCookieManager = CookieManager.getInstance()
            usesIsolatedProfile = false
        }
        cookieManager = activeCookieManager

        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.allowFileAccessFromFileURLs = false
        view.settings.allowUniversalAccessFromFileURLs = false
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (!isUrlAllowedForPluginDomain(url, allowedDomain)) {
                    return
                }
                val cookies = activeCookieManager.getCookie(url) ?: return
                if (cookies.split(';').any { it.trim().startsWith("$loginCookie=") }) {
                    getSharedPreferences(
                        AndroidPluginPreferences.fileName(manifest.pluginId), MODE_PRIVATE
                    ).edit { putString(login.key, cookies) }
                    setResult(RESULT_OK)
                    if (!usesIsolatedProfile) {
                        activeCookieManager.removeAllCookies {
                            activeCookieManager.flush()
                            finish()
                        }
                    } else {
                        finish()
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url?.toString()
                return !isUrlAllowedForPluginDomain(target, allowedDomain)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return !isUrlAllowedForPluginDomain(url, allowedDomain)
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                webView = null
                finish()
                return true
            }
        }
        if (!usesIsolatedProfile) {
            activeCookieManager.removeAllCookies {
                activeCookieManager.flush()
                view.loadUrl(loginUrl)
            }
        } else {
            view.loadUrl(loginUrl)
        }
    }

    override fun onDestroy() {
        if (!usesIsolatedProfile) {
            cookieManager?.let { cm ->
                cm.removeAllCookies(null)
                cm.flush()
            }
        }
        webView?.let {
            it.stopLoading()
            it.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVICE_ID = "service_id"

        private val CORE_DOMAIN_DENYLIST = setOf(
            "youtube.com",
            "youtu.be",
            "google.com",
            "bilibili.com",
            "bilivideo.com",
            "nicovideo.jp",
        )

        internal fun resolveAllowedPluginDomain(loginUrl: String?): String? {
            if (loginUrl.isNullOrBlank()) return null
            val httpUrl = loginUrl.toHttpUrlOrNull() ?: return null
            if (!httpUrl.isHttps) return null
            val domain = httpUrl.topPrivateDomain()?.lowercase(Locale.ROOT) ?: return null
            if (domain in CORE_DOMAIN_DENYLIST) return null
            return domain
        }

        internal fun isUrlAllowedForPluginDomain(candidateUrl: String?, allowedDomain: String): Boolean {
            if (candidateUrl.isNullOrBlank()) return false
            val expected = allowedDomain.trim().lowercase(Locale.ROOT)
            if (expected.isEmpty() || expected in CORE_DOMAIN_DENYLIST) return false
            val httpUrl = candidateUrl.toHttpUrlOrNull() ?: return false
            if (!httpUrl.isHttps) return false
            val domain = httpUrl.topPrivateDomain()?.lowercase(Locale.ROOT) ?: return false
            if (domain in CORE_DOMAIN_DENYLIST) return false
            return domain == expected
        }

        internal fun buildProfileName(pluginId: String): String {
            val safe = pluginId.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifEmpty { "unknown" }
            return "plugin_$safe"
        }
    }
}
