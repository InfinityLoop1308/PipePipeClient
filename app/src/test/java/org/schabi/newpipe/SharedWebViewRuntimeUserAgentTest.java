package org.schabi.newpipe;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SharedWebViewRuntimeUserAgentTest {
    @Test
    public void tvBoxUserAgentIsDeclaredMobile() {
        assertEquals("Mozilla/5.0 (Linux; Android 9; TX3 Build/PPR1.180610.011) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 "
                        + "Chrome/68.0.3440.91 Mobile Safari/537.36",
                SharedWebViewRuntime.normalizeUserAgent(
                        "Mozilla/5.0 (Linux; Android 9; TX3 Build/PPR1.180610.011; wv) "
                                + "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 "
                                + "Chrome/68.0.3440.91 Safari/537.36"));
    }

    @Test
    public void phoneUserAgentKeepsItsMobileToken() {
        assertEquals("Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Version/4.0 Chrome/134.0.6998.135 "
                        + "Mobile Safari/537.36",
                SharedWebViewRuntime.normalizeUserAgent(
                        "Mozilla/5.0 (Linux; Android 16; Pixel 9; wv) AppleWebKit/537.36 "
                                + "(KHTML, like Gecko) Version/4.0 Chrome/134.0.6998.135 "
                                + "Mobile Safari/537.36"));
    }

    @Test
    public void userAgentWithoutSafariIsLeftAlone() {
        assertEquals("Mozilla/5.0 (Linux; Android 9; TX3) AppleWebKit/537.36",
                SharedWebViewRuntime.normalizeUserAgent(
                        "Mozilla/5.0 (Linux; Android 9; TX3; wv) AppleWebKit/537.36"));
    }
}
