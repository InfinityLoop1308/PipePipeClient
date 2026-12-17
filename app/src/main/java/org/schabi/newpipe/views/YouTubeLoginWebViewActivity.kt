package org.schabi.newpipe.views

import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import org.schabi.newpipe.SharedWebViewRuntime
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.youtube.checkYoutubeInitialAttestationChallenge

class YouTubeLoginWebViewActivity : BaseLoginWebViewActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var checking = false
    private var pageGeneration = 0
    private var navigatedHome = false

    override fun getLoginUrl() = "https://www.youtube.com/signin"
    override fun getSuccessCookieIndicator() = "LOGIN_INFO="

    override fun configureWebView() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.userAgentString = SharedWebViewRuntime.getUserAgent(this)
    }

    override fun handleSuccessfulLogin(cookies: String) {
        finishWithResult(Intent().putExtra("cookies", cookies))
    }

    override fun createWebViewClient() = object : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            checking = false
            pageGeneration++
            handler.removeCallbacksAndMessages(null)
        }

        override fun onPageFinished(view: WebView, url: String) {
            val cookies = CookieManager.getInstance().getCookie(HOME)
            if (!YoutubeParsingHelper.hasAuthenticationCookies(cookies)) return
            val uri = Uri.parse(url)
            val isHomeHost = uri.host?.endsWith(".youtube.com", ignoreCase = true) == true
            if (uri.scheme != "https" || !isHomeHost || uri.path != "/") {
                if (!navigatedHome) {
                    navigatedHome = true
                    view.loadUrl(HOME)
                }
                return
            }
            if (checking) return
            checking = true
            val generation = pageGeneration
            handler.postDelayed({
                if (isFinishing || isDestroyed || generation != pageGeneration) return@postDelayed
                view.checkYoutubeInitialAttestationChallenge { result ->
                    if (isFinishing || isDestroyed || generation != pageGeneration) {
                        return@checkYoutubeInitialAttestationChallenge
                    }
                    val refreshedCookies = CookieManager.getInstance().getCookie(HOME)
                    if (result.getOrNull() == true &&
                        YoutubeParsingHelper.hasAuthenticationCookies(refreshedCookies)
                    ) {
                        CookieManager.getInstance().flush()
                        handleSuccessfulLogin(refreshedCookies)
                    } else {
                        checking = false
                    }
                }
            }, 5_000L)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        const val HOME = "https://www.youtube.com/"
    }
}
