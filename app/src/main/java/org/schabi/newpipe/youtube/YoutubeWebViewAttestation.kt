package org.schabi.newpipe.youtube

import android.webkit.WebView
import com.grack.nanojson.JsonParser

/** Reads the loaded page without making another request. Failure is distinct from absence. */
internal fun WebView.checkYoutubeInitialAttestationChallenge(onResult: (Result<Boolean>) -> Unit) {
    evaluateJavascript("document.documentElement.outerHTML") { result ->
        val challenge = runCatching {
            val html = requireNotNull(JsonParser.array().from("[$result]").getString(0)) {
                "Could not read the YouTube page HTML"
            }
            hasYoutubeInitialAttestationChallenge(html)
        }
        onResult(challenge)
    }
}
