package org.schabi.newpipe.player;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * A playback failure, translated out of ExoPlayer's {@code PlaybackException}.
 *
 * <p>This is what leaves the player package on playback failure, so that listeners, error
 * notifications and the error UI do not need to depend on the media engine. The engine-specific
 * code and the original exception are kept as the {@link #getCause() cause}.</p>
 */
public final class PlayerError extends Exception {

    public enum Type {
        NETWORK,
        ANTI_BOT,
        SOURCE,
        MEDIA_PARSING,
        DECODER_INIT,
        SURFACE_RELEASED,
        RENDERER,
        LIVE_WINDOW,
        OTHER,
    }

    /** Codec paths implicated in the failure whose workaround is not yet enabled. */
    public enum CodecIssue { OUTPUT_SURFACE, ASYNC_QUEUEING }

    private final int errorCode;
    @NonNull private final String errorCodeName;
    @NonNull private final Type type;
    @Nullable private final CodecIssue codecIssue;

    public PlayerError(final int errorCode, @NonNull final String errorCodeName,
                       @NonNull final Type type, @Nullable final CodecIssue codecIssue,
                       @Nullable final Throwable cause) {
        super(errorCodeName, cause);
        this.errorCode = errorCode;
        this.errorCodeName = errorCodeName;
        this.type = type;
        this.codecIssue = codecIssue;
    }

    @Nullable
    public CodecIssue getCodecIssue() {
        return codecIssue;
    }

    public int getErrorCode() {
        return errorCode;
    }

    @NonNull
    public String getErrorCodeName() {
        return errorCodeName;
    }

    @NonNull
    public Type getType() {
        return type;
    }
}
