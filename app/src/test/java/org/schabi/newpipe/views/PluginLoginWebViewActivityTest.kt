package org.schabi.newpipe.views

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.schabi.newpipe.OkHttpPublicSuffixTestHelper

class PluginLoginWebViewActivityTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun setUpPublicSuffixList() {
            OkHttpPublicSuffixTestHelper.install()
        }
    }

    @Test
    fun resolveAllowedPluginDomainEnforcesHttpsPublicSuffixAndDenylist() {
        assertEquals(
            "example.com",
            PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://login.example.com/auth"),
        )
        assertEquals(
            "example.co.jp",
            PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://sso.example.co.jp/login"),
        )
        assertEquals(
            "myplugin.github.io",
            PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://myplugin.github.io/auth"),
        )

        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("http://login.example.com/auth"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://198.51.100.10/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://localhost/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://accounts.google.com/signin"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://m.youtube.com/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://youtu.be/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://passport.bilibili.com/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://cdn.bilivideo.com/login"))
        assertNull(PluginLoginWebViewActivity.resolveAllowedPluginDomain("https://account.nicovideo.jp/login"))
    }

    @Test
    fun isUrlAllowedForPluginDomainBlocksCrossSiteAndCoreDomains() {
        assertTrue(
            PluginLoginWebViewActivity.isUrlAllowedForPluginDomain(
                "https://auth.example.co.jp/callback",
                "example.co.jp",
            ),
        )
        assertFalse(
            PluginLoginWebViewActivity.isUrlAllowedForPluginDomain(
                "https://evil.co.jp/callback",
                "example.co.jp",
            ),
        )
        assertFalse(
            PluginLoginWebViewActivity.isUrlAllowedForPluginDomain(
                "https://other.github.io/callback",
                "myplugin.github.io",
            ),
        )
        assertFalse(
            PluginLoginWebViewActivity.isUrlAllowedForPluginDomain(
                "https://www.youtube.com/",
                "example.co.jp",
            ),
        )
        assertFalse(
            PluginLoginWebViewActivity.isUrlAllowedForPluginDomain(
                "http://auth.example.co.jp/callback",
                "example.co.jp",
            ),
        )
    }

    @Test
    fun buildProfileNameSanitizesPluginId() {
        assertEquals(
            "plugin_com.example_video-1",
            PluginLoginWebViewActivity.buildProfileName("com.example/video-1"),
        )
    }
}
