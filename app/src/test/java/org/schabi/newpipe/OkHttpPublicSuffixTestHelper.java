package org.schabi.newpipe;

import okhttp3.internal.publicsuffix.BasePublicSuffixList;
import okhttp3.internal.publicsuffix.PublicSuffixDatabase;
import okhttp3.internal.publicsuffix.PublicSuffixList;
import okio.ByteString;
import okio.Okio;
import okio.Source;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * OkHttp 5's Android artifact loads PublicSuffixDatabase.list via Android assets
 * (PlatformRegistry.applicationContext), which is unavailable in pure JVM unit tests.
 * This test helper wires OkHttp's own PublicSuffixDatabase to the classpath resource when
 * present or falls back to a deterministic sorted PSL subset covering public/private suffixes.
 */
public final class OkHttpPublicSuffixTestHelper {
    private static final String PSL_RESOURCE =
            "/okhttp3/internal/publicsuffix/PublicSuffixDatabase.list";

    private OkHttpPublicSuffixTestHelper() {
    }

    public static void install() {
        final InputStream stream =
                PublicSuffixDatabase.class.getResourceAsStream(PSL_RESOURCE);
        final PublicSuffixList psl;
        if (stream != null) {
            psl = new BasePublicSuffixList() {
                @Override
                public Object getPath() {
                    return PSL_RESOURCE;
                }

                @Override
                public Source listSource() {
                    return Okio.source(stream);
                }
            };
        } else {
            final List<String> rules = Arrays.asList(
                    "be", "co.jp", "co.uk", "com", "github.io", "jp", "net", "org", "uk");
            Collections.sort(rules);
            final ByteString encoded = ByteString.encodeUtf8(String.join("\n", rules) + "\n");
            psl = new PublicSuffixList() {
                @Override
                public void ensureLoaded() {
                }

                @Override
                public ByteString getBytes() {
                    return encoded;
                }

                @Override
                public ByteString getExceptionBytes() {
                    return ByteString.EMPTY;
                }
            };
        }
        try {
            final PublicSuffixDatabase db = new PublicSuffixDatabase(psl);
            final Field instanceField = PublicSuffixDatabase.class.getDeclaredField("instance");
            instanceField.setAccessible(true);
            instanceField.set(null, db);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError("Failed to initialize OkHttp PublicSuffixDatabase for test", e);
        }
    }
}
