package org.schabi.newpipe;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.net.URL;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DownloaderImplSecurityTest {

    @BeforeClass
    public static void setUpPublicSuffixList() {
        OkHttpPublicSuffixTestHelper.install();
    }

    @Test
    public void sameRegistrableSiteUsesPublicSuffixList() {
        assertTrue(DownloaderImpl.sameRegistrableSite("a.example.co.jp", "b.example.co.jp"));
        assertFalse(DownloaderImpl.sameRegistrableSite("foo.co.jp", "bar.co.jp"));
        assertFalse(DownloaderImpl.sameRegistrableSite("alice.github.io", "bob.github.io"));
        assertTrue(DownloaderImpl.sameRegistrableSite("sub.alice.github.io", "alice.github.io"));
        assertTrue(DownloaderImpl.sameRegistrableSite("m.youtube.com", "www.youtube.com"));
        assertFalse(DownloaderImpl.sameRegistrableSite("www.youtube.com", "rr1.googlevideo.com"));
        assertTrue(DownloaderImpl.sameRegistrableSite("198.51.100.1", "198.51.100.1"));
        assertFalse(DownloaderImpl.sameRegistrableSite("198.51.100.1", "198.51.100.2"));
    }

    @Test
    public void validatePublicHttpsUrlRejectsCleartextAndPrivateAddresses() throws Exception {
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("http://example.com/video.mp4")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://127.0.0.1/secret")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://10.0.0.1/secret")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://192.168.1.1/secret")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://169.254.169.254/latest")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://[::1]/secret")));
        assertThrows(IOException.class, () ->
                DownloaderImpl.validatePublicHttpsUrl(new URL("https://[fc00::1]/secret")));
    }
}
