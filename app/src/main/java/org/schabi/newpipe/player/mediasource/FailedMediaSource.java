package org.schabi.newpipe.player.mediasource;

import android.util.Log;

import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.Timeline;
import com.google.android.exoplayer2.source.BaseMediaSource;
import com.google.android.exoplayer2.source.MediaPeriod;
import com.google.android.exoplayer2.source.SilenceMediaSource;
import com.google.android.exoplayer2.source.SinglePeriodTimeline;
import com.google.android.exoplayer2.upstream.Allocator;
import com.google.android.exoplayer2.upstream.TransferListener;

import org.schabi.newpipe.error.ErrorResolver;
import org.schabi.newpipe.error.RetryPolicy;
import org.schabi.newpipe.player.mediaitem.ExoMediaItems;
import org.schabi.newpipe.player.mediaitem.PlayerMediaItem;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class FailedMediaSource extends BaseMediaSource implements ManagedMediaSource {
    /**
     * Play 2 seconds of silence when the source must not be retried automatically.
     *
     * This silence duration allows user to react and have time to jump to a previous stream,
     * while still provide a smooth playback experience. A duration lower than 1 second is
     * not recommended, it may cause ExoPlayer to buffer for a while.
     * */
    public static final long SILENCE_DURATION_US = TimeUnit.SECONDS.toMicros(2);
    public static final MediaPeriod SILENT_MEDIA = makeSilentMediaPeriod(SILENCE_DURATION_US);

    private final String TAG = "FailedMediaSource@" + Integer.toHexString(hashCode());
    private final PlayerMediaItem playQueueItem;
    private final Throwable error;
    private final RetryPolicy retryPolicy;
    private final long retryTimestamp;
    private final MediaItem mediaItem;

    private FailedMediaSource(@NonNull final PlayerMediaItem playQueueItem,
                              @NonNull final Throwable error) {
        this.playQueueItem = playQueueItem;
        this.error = error;
        this.retryPolicy = ErrorResolver.retryPolicy(error);
        this.retryTimestamp = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(3);
        this.mediaItem = ExoMediaItems.asExoMediaItem(
                playQueueItem.withErrors(Collections.singletonList(error)));
    }

    public static FailedMediaSource of(@NonNull final PlayerMediaItem playQueueItem,
                                       @NonNull final Throwable error) {
        return new FailedMediaSource(playQueueItem, error);
    }

    public PlayerMediaItem getStream() {
        return playQueueItem;
    }

    public Throwable getError() {
        return error;
    }

    private boolean canRetry() {
        return retryPolicy == RetryPolicy.AUTOMATIC
                && System.currentTimeMillis() >= retryTimestamp;
    }

    @Override
    public MediaItem getMediaItem() {
        return mediaItem;
    }

    /**
     * Skip non-automatic failures with a silent timeline, retaining the original error in
     * the item metadata. Automatic failures instead reach ExoPlayer's recovery path.
     */
    @Override
    protected void prepareSourceInternal(@Nullable final TransferListener mediaTransferListener) {
        Log.e(TAG, "Loading failed source: ", error);
        if (retryPolicy != RetryPolicy.AUTOMATIC) {
            refreshSourceInfo(makeSilentMediaTimeline(SILENCE_DURATION_US, mediaItem));
        }
    }

    @Override
    public void maybeThrowSourceInfoRefreshError() throws IOException {
        if (retryPolicy == RetryPolicy.AUTOMATIC) {
            throw error instanceof IOException ? (IOException) error : new IOException(error);
        }
    }

    /**
     * This method is only called if {@link #prepareSourceInternal(TransferListener)}
     * refreshes the source info with no exception. All parameters are ignored as this
     * returns a static and reused piece of silent audio.
     *
     * @param id                The identifier of the period.
     * @param allocator         An {@link Allocator} from which to obtain media buffer allocations.
     * @param startPositionUs   The expected start position, in microseconds.
     * @return The common {@link MediaPeriod} holding the silence.
     */
    @Override
    public MediaPeriod createPeriod(final MediaPeriodId id,
                                    final Allocator allocator,
                                    final long startPositionUs) {
        return SILENT_MEDIA;
    }

    @Override
    public void releasePeriod(final MediaPeriod mediaPeriod) {
        /* Do Nothing (we want to keep re-using the Silent MediaPeriod) */
    }

    @Override
    protected void releaseSourceInternal() {
        /* Do Nothing, no clean-up for processing/extra thread is needed by this MediaSource */
    }

    @Override
    public boolean shouldBeReplacedWith(@NonNull final PlayerMediaItem newIdentity,
                                        final boolean isInterruptable) {
        return !newIdentity.getUuid().equals(playQueueItem.getUuid()) || canRetry();
    }

    @Override
    public boolean isStreamEqual(@NonNull final PlayerMediaItem stream) {
        return playQueueItem.getUuid().equals(stream.getUuid());
    }

    public static final class MediaSourceResolutionException extends Exception {
        public MediaSourceResolutionException(final String message) {
            super(message);
        }
    }

    private static Timeline makeSilentMediaTimeline(final long durationUs,
                                                    @NonNull final MediaItem mediaItem) {
        return new SinglePeriodTimeline(
                durationUs,
                /* isSeekable= */ true,
                /* isDynamic= */ false,
                /* useLiveConfiguration= */ false,
                /* manifest= */ null,
                mediaItem);
    }

    private static MediaPeriod makeSilentMediaPeriod(final long durationUs) {
        return new SilenceMediaSource.Factory()
                .setDurationUs(durationUs)
                .createMediaSource()
                .createPeriod(null, null, 0);
    }
}
