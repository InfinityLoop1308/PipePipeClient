package org.schabi.newpipe.views

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.error.ReCaptchaActivity

class LoginAndChallengeUrlSecurityTest {

    @Test
    fun loginAndChallengeUrlFiltersAllowPublicHttpsAndRejectPrivateLoopbackAndNonHttps() {
        val allowed = listOf(
            "https://www.youtube.com/signin",
            "https://accounts.google.com/o/oauth2/v2/auth",
            "https://passport.bilibili.com/login",
            "https://198.51.100.10/challenge",
        )
        for (url in allowed) {
            assertTrue("Expected login URL allowed: $url", BaseLoginWebViewActivity.isAllowedLoginUrl(url))
            assertTrue("Expected challenge URL allowed: $url", ReCaptchaActivity.isAllowedChallengeUrl(url))
        }

        val blocked = listOf(
            null,
            "",
            "http://www.youtube.com/signin",
            "file:///etc/hosts",
            "javascript:alert(1)",
            "data:text/html,<h1>x</h1>",
            "https://localhost/admin",
            "https://localhost./admin",
            "https://sub.localhost/admin",
            "https://printer.local/admin",
            "https://svc.internal/secret",
            "https://router.home.arpa/",
            "https://intranet/admin",
            "https://127.0.0.1/secret",
            "https://127.1/secret",
            "https://0177.0.0.1/secret",
            "https://0x7f.1/secret",
            "https://2130706433/secret",
            "https://0x7f000001/secret",
            "https://10.0.0.1/secret",
            "https://10.1/secret",
            "https://172.16.0.1/secret",
            "https://192.168.1.1/secret",
            "https://169.254.169.254/latest/meta-data/",
            "https://100.64.0.1/cgnat",
            "https://0.0.0.0/",
            "https://[::1]/secret",
            "https://[::ffff:127.0.0.1]/secret",
            "https://[fc00::1]/secret",
            "https://[fe80::1]/secret",
            "https://[::]/secret",
        )
        for (url in blocked) {
            assertFalse("Expected login URL blocked: $url", BaseLoginWebViewActivity.isAllowedLoginUrl(url))
            assertFalse("Expected challenge URL blocked: $url", ReCaptchaActivity.isAllowedChallengeUrl(url))
        }
    }

    @Test
    fun sanitizeRecaptchaUrlFallsBackToYoutubeForUnsafeUrls() {
        assertEquals(
            "https://www.youtube.com/watch?v=abc",
            ReCaptchaActivity.sanitizeRecaptchaUrl("https://www.youtube.com/watch?v=abc&pbj=1"),
        )
        assertEquals(
            ReCaptchaActivity.YT_URL,
            ReCaptchaActivity.sanitizeRecaptchaUrl("https://127.0.0.1/recaptcha"),
        )
        assertEquals(
            ReCaptchaActivity.YT_URL,
            ReCaptchaActivity.sanitizeRecaptchaUrl("https://192.168.1.1/recaptcha"),
        )
        assertEquals(
            ReCaptchaActivity.YT_URL,
            ReCaptchaActivity.sanitizeRecaptchaUrl("https://[::1]/recaptcha"),
        )
        assertEquals(
            ReCaptchaActivity.YT_URL,
            ReCaptchaActivity.sanitizeRecaptchaUrl("http://www.youtube.com/"),
        )
    }
}
