package org.schabi.newpipe.util;

import static org.schabi.newpipe.extractor.utils.Utils.isBlank;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;

import android.util.Log;
import android.widget.ImageView;
import com.squareup.picasso.Cache;
import com.squareup.picasso.LruCache;
import com.squareup.picasso.OkHttp3Downloader;
import com.squareup.picasso.Picasso;
import com.squareup.picasso.RequestCreator;
import com.squareup.picasso.Target;
import com.squareup.picasso.Transformation;

import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class PicassoHelper {
    public static final String PLAYER_THUMBNAIL_TAG = "PICASSO_PLAYER_THUMBNAIL_TAG";
    private static final String PLAYER_THUMBNAIL_TRANSFORMATION_KEY
            = "PICASSO_PLAYER_THUMBNAIL_TRANSFORMATION_KEY";
    private static final String TAG = "PicassoHelper";

    private PicassoHelper() {
    }

    private static Cache picassoCache;
    private static OkHttpClient picassoDownloaderClient;

    // suppress because terminate() is called in App.onTerminate(), preventing leaks
    @SuppressLint("StaticFieldLeak")
    private static Picasso picassoInstance;

    private static boolean shouldLoadImages;

    private static final Transformation transformation = new Transformation() {
        @Override
        public Bitmap transform(final Bitmap source) {
            final float notificationThumbnailWidth = Math.min(
                    600,
                    source.getWidth());

            final Bitmap result = Bitmap.createScaledBitmap(
                    source,
                    (int) notificationThumbnailWidth,
                    (int) (source.getHeight()
                            / (source.getWidth() / notificationThumbnailWidth)),
                    true);

            if (result == source) {
                // create a new mutable bitmap to prevent strange crashes on some
                // devices (see #4638)
                try {
                    final Bitmap copied = Bitmap.createScaledBitmap(
                            source,
                            (int) notificationThumbnailWidth - 1,
                            (int) (source.getHeight() / (source.getWidth()
                                    / (notificationThumbnailWidth - 1))),
                            true);
                    source.recycle();
                    return copied;
                } catch (final IllegalArgumentException e) {
                    Log.e("PicassoHelper", "Failed to create scaled down copied bitmap", e);
                    return result;
                }

            } else {
                source.recycle();
                return result;
            }
        }

        @Override
        public String key() {
            return PLAYER_THUMBNAIL_TRANSFORMATION_KEY;
        }
    };

    public static void init(final Context context) {
        picassoCache = new LruCache(512 * 1024 * 1024);
        final DownloaderImpl downloader = DownloaderImpl.getInstance();
        final OkHttpClient.Builder clientBuilder = downloader != null
                ? downloader.getClient().newBuilder()
                : new OkHttpClient.Builder();
        picassoDownloaderClient = clientBuilder
                .cache(new okhttp3.Cache(new File(context.getCacheDir(), "picasso-cache"),
                        512 * 1024 * 1024))
                // this should already be the default timeout in OkHttp3, but just to be sure...
                .callTimeout(15, TimeUnit.SECONDS)
                .addInterceptor(PicassoHelper::addServiceImageHeaders)
                .build();

        picassoInstance = new Picasso.Builder(context)
//                .memoryCache(picassoCache) // memory cache
                .downloader(new OkHttp3Downloader(picassoDownloaderClient)) // disk cache
                .defaultBitmapConfig(Bitmap.Config.RGB_565)
                .build();
    }

    /**
     * Adds the headers a service declares for the image being loaded
     * ({@link StreamingService#getImageRequestHeaders(String)}). Image urls are persisted as
     * plain strings, so the owner is looked up per request instead of being remembered.
     */
    private static Response addServiceImageHeaders(final Interceptor.Chain chain)
            throws IOException {
        final Request request = chain.request();
        final String url = request.url().toString();
        for (final StreamingService service : ServiceList.all()) {
            final Map<String, String> headers;
            try {
                headers = service.getImageRequestHeaders(url);
            } catch (final RuntimeException e) {
                // a faulty plugin must not break image loading for everything else
                Log.e(TAG, "Image headers of " + service + " failed", e);
                continue;
            }
            if (headers == null) {
                continue;
            }
            final Request.Builder builder = request.newBuilder();
            for (final Map.Entry<String, String> header : headers.entrySet()) {
                try {
                    builder.header(header.getKey(), header.getValue());
                } catch (final IllegalArgumentException e) {
                    Log.w(TAG, "Ignoring invalid image header from " + service, e);
                }
            }
            return chain.proceed(builder.build());
        }
        return chain.proceed(request);
    }

    public static void terminate() {
        picassoCache = null;
        picassoDownloaderClient = null;

        if (picassoInstance != null) {
            picassoInstance.shutdown();
            picassoInstance = null;
        }
    }

    public static void clearCache(final Context context) throws IOException {
        picassoInstance.shutdown();
        picassoCache.clear(); // clear memory cache
        final okhttp3.Cache diskCache = picassoDownloaderClient.cache();
        if (diskCache != null) {
            diskCache.delete(); // clear disk cache
        }
        init(context);
    }

    public static void cancelTag(final Object tag) {
        picassoInstance.cancelTag(tag);
    }

    /**
     * Stops any load still running for this view.
     *
     * Needed by anything that writes a bitmap into an ImageView directly while a Picasso load for
     * the same view may still be in flight, otherwise the load finishes later and paints over it.
     *
     * @param view the view whose pending request should be abandoned
     */
    public static void cancelRequest(final ImageView view) {
        picassoInstance.cancelRequest(view);
    }

    public static void setIndicatorsEnabled(final boolean enabled) {
        picassoInstance.setIndicatorsEnabled(enabled); // useful for debugging
    }

    public static void setShouldLoadImages(final boolean shouldLoadImages) {
        PicassoHelper.shouldLoadImages = shouldLoadImages;
    }

    public static boolean getShouldLoadImages() {
        return shouldLoadImages;
    }


    public static RequestCreator loadAvatar(final String url) {
        return loadImageDefault(url, R.drawable.buddy).transform(transformation);
    }

    public static RequestCreator loadThumbnail(final String url) {
        return loadImageDefault(url, R.drawable.dummy_thumbnail).transform(transformation);
    }

    public static RequestCreator loadBanner(final String url) {
        return loadImageDefault(url, R.drawable.channel_banner);
    }

    public static RequestCreator loadPlaylistThumbnail(final String url) {
        return loadImageDefault(url, R.drawable.dummy_thumbnail_playlist).transform(transformation);
    }

    /** Downloaded artwork is independent of the setting for displaying images in the UI. */
    public static RequestCreator loadDownloadThumbnail(final String url) {
        return picassoInstance.load(url).resize(1024, 1024).centerInside().onlyScaleDown();
    }

    public static RequestCreator loadSeekbarThumbnailPreview(final String url) {
        return picassoInstance.load(url); ///should not transform, see https://github.com/InfinityLoop1308/PipePipe/issues/215
    }

    public static RequestCreator loadScaledDownThumbnail(final Context context, final String url){ // reserve for compatibility
        return loadScaledDownThumbnail(context, url, false);
    }

    public static RequestCreator loadScaledDownThumbnail(final Context context, final String url,
                                                         final boolean shouldSetTag) {
        // scale down the notification thumbnail for performance
        final RequestCreator requestCreator = loadImageDefault(url, R.drawable.dummy_thumbnail)
                .transform(transformation);
        return shouldSetTag ? requestCreator.tag(PLAYER_THUMBNAIL_TAG) : requestCreator;
    }

    /** Fetch the encoded image with the same cache and service headers as Picasso. */
    static ResponseBody openImage(final String url) throws IOException {
        if (!shouldLoadImages || isBlank(url)) {
            throw new IOException("Image loading disabled or URL missing");
        }
        final Request request = new Request.Builder().url(url).build();
        final Response response = picassoDownloaderClient.newCall(request).execute();
        if (!response.isSuccessful()) {
            response.close();
            throw new IOException("Image request failed: HTTP " + response.code());
        }
        return response.body();
    }

    public static RequestCreator loadOrigin(final String url) {
        return loadImageDefault(url, R.drawable.dummy_thumbnail_playlist);
    }


    public static void loadNotificationIcon(final String url,
                                            final Consumer<Bitmap> bitmapConsumer) {
        loadImageDefault(url, R.drawable.ic_pipepipe)
                .into(new Target() {
                    @Override
                    public void onBitmapLoaded(final Bitmap bitmap, final Picasso.LoadedFrom from) {
                        bitmapConsumer.accept(bitmap);
                    }

                    @Override
                    public void onBitmapFailed(final Exception e, final Drawable errorDrawable) {
                        bitmapConsumer.accept(null);
                    }

                    @Override
                    public void onPrepareLoad(final Drawable placeHolderDrawable) {
                        // Nothing to do
                    }
                });
    }


    private static RequestCreator loadImageDefault(final String url, final int placeholderResId) {
        if (!shouldLoadImages || isBlank(url)) {
            return picassoInstance
                    .load((String) null)
                    .placeholder(placeholderResId) // show placeholder when no image should load
                    .error(placeholderResId);
        } else {
            return picassoInstance
                    .load(url)
                    .error(placeholderResId); // don't show placeholder while loading, only on error
        }
    }
}
