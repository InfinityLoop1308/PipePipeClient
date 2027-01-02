package org.schabi.newpipe.views

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.plugin.PluginLogin
import org.schabi.newpipe.plugin.AndroidPluginPreferences
import org.schabi.newpipe.plugin.PluginManager

/**
 * Cookie based web login for a plugin that declares `login` in plugin.json. The cookie
 * header is stored in the plugin's preferences, where the plugin reads it.
 */
class PluginLoginWebViewActivity : AppCompatActivity() {

    private var webView: WebView? = null

    private fun isAllowedHttpsUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val parsed = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
        return "https".equals(parsed.scheme, ignoreCase = true) && !parsed.host.isNullOrBlank()
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manifest = PluginManager.getLoadedManifest(intent.getIntExtra(EXTRA_SERVICE_ID, -1))
        val login = manifest?.login
        val loginUrl = login?.url
        val loginCookie = login?.cookie
        if (manifest == null || login?.type != PluginLogin.Type.COOKIE ||
            loginUrl == null || loginCookie == null || !isAllowedHttpsUrl(loginUrl)
        ) {
            finish()
            return
        }
        setContentView(R.layout.login_webview)

        val view = findViewById<WebView>(R.id.login_webview)
        webView = view
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.allowFileAccess = false
        view.settings.allowContentAccess = false
        view.settings.allowFileAccessFromFileURLs = false
        view.settings.allowUniversalAccessFromFileURLs = false
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                val cookies = CookieManager.getInstance().getCookie(url) ?: return
                if (cookies.split(';').any { it.trim().startsWith(loginCookie + "=") }) {
                    getSharedPreferences(
                        AndroidPluginPreferences.fileName(manifest.pluginId), MODE_PRIVATE
                    ).edit { putString(login.key, cookies) }
                    setResult(RESULT_OK)
                    finish()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url?.toString()
                return !isAllowedHttpsUrl(target)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                return !isAllowedHttpsUrl(url)
            }
        }
        view.loadUrl(loginUrl)
    }

    override fun onDestroy() {
        webView?.let {
            it.stopLoading()
            it.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SERVICE_ID = "service_id"
    }
}
