package org.schabi.newpipe.views;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.appcompat.app.AppCompatActivity;
import org.schabi.newpipe.R;

public abstract class BaseLoginWebViewActivity extends AppCompatActivity {

    protected WebView webView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.login_webview);

        webView = findViewById(R.id.login_webview);
        hardenWebView(webView);
        configureWebView();
        hardenWebView(webView);
        webView.setWebViewClient(createWebViewClient());
        loadLoginUrl();
    }

    @SuppressWarnings("deprecation")
    private static void hardenWebView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
    }

    protected static boolean isAllowedLoginUrl(String url) {
        if (url == null) {
            return false;
        }
        Uri uri = Uri.parse(url);
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null;
    }

    protected abstract String getLoginUrl();
    protected abstract String getSuccessCookieIndicator();
    protected abstract void configureWebView();
    protected abstract WebViewClient createWebViewClient();
    protected abstract void handleSuccessfulLogin(String cookies);

    protected void loadLoginUrl() {
        String url = getLoginUrl();
        if (isAllowedLoginUrl(url)) {
            webView.loadUrl(url);
        } else {
            finish();
        }
    }

    protected void finishWithResult(Intent intent) {
        setResult(RESULT_OK, intent);
        runOnUiThread(() -> {
            if (!isFinishing()) {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.onPause();
                webView.removeAllViews();
                webView.destroy();
                finish();
            }
        });
    }

    protected class StandardWebViewClient extends WebViewClient {
        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null && cookies.contains(getSuccessCookieIndicator())) {
                handleSuccessfulLogin(cookies);
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request != null && request.getUrl() != null ? request.getUrl().toString() : null;
            if (!isAllowedLoginUrl(url)) {
                return true;
            }
            return false;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            if (!isAllowedLoginUrl(url)) {
                return true;
            }
            return false;
        }
    }
}
