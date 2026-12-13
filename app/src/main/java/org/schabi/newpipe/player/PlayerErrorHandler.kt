package org.schabi.newpipe.player

import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.exoplayer2.ExoPlaybackException
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_DECODING_FAILED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_NO_PERMISSION
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_IO_UNSPECIFIED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_TIMEOUT
import com.google.android.exoplayer2.PlaybackException.ERROR_CODE_UNSPECIFIED
import org.schabi.newpipe.R
import org.schabi.newpipe.error.ErrorInfo
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.error.UserAction
import org.schabi.newpipe.extractor.services.youtube.sabr.exception.SabrAttestationException
import org.schabi.newpipe.player.datasource.SabrLogicException
import java.util.Locale

/**
 * The playback error policy of a [Player].
 *
 * Owns what happens when ExoPlayer reports a [PlaybackException]: which errors can be recovered
 * and how, when a recovery cooldown applies, when the user is told about the failure, and what
 * [PlayerError] is pushed to the player listeners.
 *
 * [Player] only keeps the primitives this handler cannot own (the playback actions to recover
 * with, the notification, and the listener fan-out), so it no longer holds any error policy.
 */
class PlayerErrorHandler(private val player: Player) {
    private val recoveryHandler = Handler(Looper.getMainLooper())
    private var recoveryItemId: String? = null

    fun clearRecoveryReport() {
        recoveryHandler.removeCallbacksAndMessages(null)
        recoveryItemId = null
    }

    private fun reportIfRecoveryStalls(error: PlaybackException) {
        val itemId = player.playQueue?.item?.uuid
        if (itemId == null) {
            clearRecoveryReport()
            createErrorNotification(toPlayerError(error))
            return
        }
        // Repeated attempts must neither extend the deadline nor report the same stall twice.
        if (recoveryItemId == itemId) return
        clearRecoveryReport()
        recoveryItemId = itemId
        val report = buildErrorInfo(toPlayerError(error))
        recoveryHandler.postDelayed({
            if (player.playQueue?.item?.uuid == itemId) {
                ErrorUtil.createNotification(player.context, report)
            } else {
                recoveryItemId = null
            }
        }, RECOVERY_GRACE_MS)
    }

    // Cooldown between automatic recoveries from a surface-released decoder-init failure, so a
    // genuinely broken surface can't loop recover->fail forever.
    private var lastSurfaceErrorRecoveryMs = 0L

    // Timestamps of the behind-live-window recoveries, oldest first. The live window keeps moving
    // so a single jump back to the live edge is normal; a burst within a short span means the
    // recovery is not sticking and the source itself has to be rebuilt.
    private val behindLiveWindowRecoveries = ArrayDeque<Long>()

    // How many source rebuilds in a short span the live window needed, to tell the user once the
    // rebuilds themselves stop helping.
    private var liveWindowEscalations = 0
    private var lastLiveWindowEscalationMs = 0L

    /**
     * Process exceptions produced by [com.google.android.exoplayer2.ExoPlayer].
     *
     * There are multiple types of errors:
     *
     *  * [ERROR_CODE_BEHIND_LIVE_WINDOW]: if the playback on livestreams is lagged too far behind
     *    the current playable window, seek to the latest timestamp and restart the playback. This
     *    error is *catchable*. Repeated failures escalate to rebuilding the source, see
     *    [recoverFromBehindLiveWindow].
     *  * From [ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE] to
     *    [ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED]: if the stream source is validated by the
     *    extractor but not recognized by the player, try to recover playback by signalling an
     *    error on the play queue.
     *  * For [ERROR_CODE_TIMEOUT], [ERROR_CODE_IO_UNSPECIFIED] and
     *    [ERROR_CODE_IO_NETWORK_CONNECTION_FAILED]: keep the recovery record and keep the player
     *    at the current state until it is ready to play by restarting the media source manager.
     *  * On any ExoPlayer specific issue internal to its device interaction, such as
     *    [ERROR_CODE_DECODER_INIT_FAILED]: terminate the playback.
     *  * For any other unspecified issue internal: set a recovery and try to restart the playback.
     *
     * For non-catchable errors, the player reports a stalled recovery or a terminal failure via a
     * notification so users are aware.
     *
     * Any error code not explicitly covered here is either unrelated to the app's use case (e.g.
     * DRM) or not recoverable (e.g. decoder error). In both cases, the player should shutdown.
     */
    fun onPlayerError(error: PlaybackException) {
        Log.e(Player.TAG, "ExoPlayer - onPlayerError() called with:", error)

        if (error.errorCode != ERROR_CODE_BEHIND_LIVE_WINDOW) {
            player.saveStreamProgressState()
        }
        var isCatchableException = false
        var handledByRecovery = false
        var dialogShown = false

        if (containsTerminalSabrException(error)) {
            // Attestation retries are handled inside the media bridge. An attestation exception
            // reaching the player has exhausted those recovery paths. SABR logic exceptions
            // describe broken source invariants, so rebuilding the same source cannot recover.
            player.onPlaybackShutdown()
        } else {
            when (error.errorCode) {
                ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                    isCatchableException = true
                    if (recoverFromBehindLiveWindow()) {
                        // Rebuilding the source stopped being enough: the window is unreachable for
                        // this stream (a device clock ahead of the stream is the usual cause). Keep
                        // recovering, but stop failing silently.
                        recordLiveWindowEscalation { createErrorNotification(toPlayerError(error)) }
                    }
                }

                ERROR_CODE_IO_FILE_NOT_FOUND,
                ERROR_CODE_IO_NO_PERMISSION,
                ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> {
                    // Source errors, signal on the play queue and move on:
                    if (!player.exoPlayerIsNull() && player.playQueue != null) {
                        player.onBufferingFailed()
                    }
                }

                ERROR_CODE_IO_UNSPECIFIED -> {
                    val causeMessage = error.cause?.message
                    if (causeMessage != null && causeMessage.contains("Response code: 403")) {
                        player.onPlaybackShutdown()
                    } else {
                        handledByRecovery = true
                        recoverWithGracePeriod(error)
                    }
                }

                ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                ERROR_CODE_IO_BAD_HTTP_STATUS,
                ERROR_CODE_TIMEOUT,
                ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                ERROR_CODE_UNSPECIFIED -> {
                    handledByRecovery = true
                    recoverWithGracePeriod(error)
                }

                ERROR_CODE_DECODER_INIT_FAILED -> {
                    val surfaceReleased = isSurfaceReleasedError(error)
                    if (surfaceReleased && System.currentTimeMillis() - lastSurfaceErrorRecoveryMs
                        > SURFACE_ERROR_RECOVERY_COOLDOWN_MS
                    ) {
                        // The decoder died because the video surface was released under it
                        // (screen off / surface lifecycle race), NOT because the device lacks a
                        // decoder. Recover like a stream error instead of killing playback with
                        // the misleading "no hardware decoder, use VLC" dialog. Cooldown-bounded
                        // so a genuinely broken surface still falls through to shutdown below.
                        lastSurfaceErrorRecoveryMs = System.currentTimeMillis()
                        handledByRecovery = true
                        recoverWithGracePeriod(error)
                    } else {
                        // Only show the dialog when a hosting activity exists AND the failure is
                        // really about decoding capability. getParentActivity() is null in the
                        // background/popup player, and AlertDialog.Builder(null) NPEs -> the app
                        // crashed on a decoder-init failure while backgrounded. The error
                        // notification below still surfaces it.
                        val parentActivity = player.getParentActivity()
                        if (parentActivity != null && !parentActivity.isFinishing
                            && !parentActivity.isDestroyed && !surfaceReleased
                        ) {
                            AlertDialog.Builder(parentActivity)
                                .setTitle(R.string.decoder_init_failure)
                                .setMessage(R.string.unable_to_decode_summary)
                                .setPositiveButton(R.string.ok) { _, _ -> }
                                .show()
                            dialogShown = true
                        }
                        player.onPlaybackShutdown()
                    }
                }

                // API, remote and renderer errors belong here:
                else -> player.onPlaybackShutdown()
            }
        }

        val playerError = toPlayerError(error)
        if (!handledByRecovery) {
            clearRecoveryReport()
            if (!isCatchableException && !dialogShown && !showMediaCodecWorkaroundHint(error)) {
                createErrorNotification(playerError)
            }
        }

        player.listeners.onPlayerError(playerError, isCatchableException)
    }

    private fun recoverWithGracePeriod(error: PlaybackException) {
        reportIfRecoveryStalls(error)
        player.setRecovery()
        player.reloadPlayQueueManager()
    }

    /**
     * Jump back to the live edge, escalating to a full source rebuild once the plain recovery
     * demonstrably stops working.
     *
     * A stale recovery position defeats the jump: [org.schabi.newpipe.player.Player.sourceOf] and
     * the queue synchronization resume playback where the window error just proved there is no
     * content anymore, so the recovery record is dropped before retrying.
     *
     * @return whether the recovery escalated to rebuilding the source
     */
    private fun recoverFromBehindLiveWindow(): Boolean {
        val nowMs = System.currentTimeMillis()
        behindLiveWindowRecoveries.addLast(nowMs)
        while (!behindLiveWindowRecoveries.isEmpty()
            && nowMs - behindLiveWindowRecoveries.first() > BEHIND_LIVE_WINDOW_BURST_WINDOW_MS
        ) {
            behindLiveWindowRecoveries.removeFirst()
        }

        val playQueue = player.playQueue
        val queueIndex = playQueue?.index ?: -1
        if (queueIndex >= 0) {
            playQueue?.unsetRecovery(queueIndex)
        }

        val escalated =
            if (behindLiveWindowRecoveries.size >= BEHIND_LIVE_WINDOW_ESCALATION_COUNT) {
                // The seek to the live edge keeps landing behind the window (device clock ahead of
                // the stream, or a stale extraction): rebuild the source, which re-resolves the
                // stream info and re-reads the manifest instead of seeking inside the old timeline
                // again. The rebuilt manager prepares a fresh source once it is loaded, so there is
                // no prepare() here on the old timeline.
                Log.e(Player.TAG, "Behind live window repeatedly, rebuilding the live source")
                behindLiveWindowRecoveries.clear()
                player.reloadPlayQueueManager()
                true
            } else {
                player.simpleExoPlayer.seekToDefaultPosition()
                player.simpleExoPlayer.prepare()
                false
            }
        // Inform the user that we are reloading the stream by switching to the buffering state,
        // which also covers the rebuild: its source is resolved asynchronously.
        player.onBuffering()
        return escalated
    }

    /**
     * Count a source rebuild caused by the live window and run [onStuck] once the rebuilds
     * themselves stop helping. Only called after an escalation, see
     * [recoverFromBehindLiveWindow].
     *
     * A rebuild longer ago than the reset window belongs to an unrelated lag, so only rebuilds that
     * keep coming are worth telling the user about.
     */
    private inline fun recordLiveWindowEscalation(onStuck: () -> Unit) {
        val nowMs = System.currentTimeMillis()
        liveWindowEscalations = if (nowMs - lastLiveWindowEscalationMs
            > BEHIND_LIVE_WINDOW_ESCALATION_RESET_MS
        ) {
            1
        } else {
            liveWindowEscalations + 1
        }
        lastLiveWindowEscalationMs = nowMs
        if (liveWindowEscalations >= BEHIND_LIVE_WINDOW_ESCALATION_LIMIT) {
            liveWindowEscalations = 0
            onStuck()
        }
    }

    private fun containsTerminalSabrException(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is SabrAttestationException || current is SabrLogicException) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun showMediaCodecWorkaroundHint(error: PlaybackException): Boolean {
        if (error.errorCode != ERROR_CODE_DECODING_FAILED
            && error.errorCode != ERROR_CODE_FAILED_RUNTIME_CHECK
        ) {
            return false
        }
        val activity = player.getParentActivity() ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        try {
            val stackTrace = Log.getStackTraceString(error)
            val hasSetOutputSurface = stackTrace.contains("setOutputSurface")
            val hasAsyncCodecAdapter = stackTrace.contains("AsynchronousMediaCodecAdapter")
                || stackTrace.contains("AsynchronousMediaCodecBufferEnqueuer")
            val message: Int
            val context = player.getContext()
            val prefs = player.getPrefs()
            if (hasSetOutputSurface && !prefs.getBoolean(
                    context.getString(
                        R.string.always_use_exoplayer_set_output_surface_workaround_key
                    ), false
                )
            ) {
                message = R.string.media_codec_surface_workaround_hint
            } else if (hasAsyncCodecAdapter && !prefs.getBoolean(
                    context.getString(R.string.disable_exoplayer_media_codec_async_queueing_key),
                    false
                )
            ) {
                message = R.string.media_codec_async_workaround_hint
            } else {
                return false
            }

            AlertDialog.Builder(activity)
                .setTitle(R.string.media_codec_workaround_hint_title)
                .setMessage(message)
                .setPositiveButton(R.string.ok, null)
                .show()
            return true
        } catch (e: Exception) {
            Log.w(Player.TAG, "Could not show decoder hint", e)
            return false
        }
    }

    /**
     * True when a decoder-init failure was caused by the video surface being released under the
     * codec (screen off / surface lifecycle race) rather than by a missing/unsupported decoder.
     */
    private fun isSurfaceReleasedError(error: PlaybackException): Boolean {
        var cause = error.cause
        var depth = 0
        while (cause != null && depth < 8) {
            val message = cause.message
            if (cause is IllegalArgumentException && message != null
                && message.lowercase(Locale.US).contains("surface")
            ) {
                return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }

    private fun toPlayerError(error: PlaybackException): PlayerError {
        val type = if (error is ExoPlaybackException) {
            when (error.type) {
                ExoPlaybackException.TYPE_SOURCE -> PlayerError.Type.SOURCE
                ExoPlaybackException.TYPE_RENDERER -> PlayerError.Type.RENDERER
                ExoPlaybackException.TYPE_UNEXPECTED -> PlayerError.Type.UNEXPECTED
                ExoPlaybackException.TYPE_REMOTE -> PlayerError.Type.REMOTE
                else -> PlayerError.Type.OTHER
            }
        } else {
            PlayerError.Type.OTHER
        }
        return PlayerError(error.errorCode, error.errorCodeName, type, error)
    }

    private fun createErrorNotification(error: PlayerError) {
        ErrorUtil.createNotification(player.context, buildErrorInfo(error))
    }

    private fun buildErrorInfo(error: PlayerError): ErrorInfo {
        val currentMetadata = player.currentMetadata
        return if (currentMetadata == null) {
            ErrorInfo(
                error, UserAction.PLAY_STREAM,
                "Player error[type=" + error.errorCodeName
                    + "] occurred, currentMetadata is null"
            )
        } else {
            ErrorInfo(
                error, UserAction.PLAY_STREAM,
                "Player error[type=" + error.errorCodeName
                    + "] occurred while playing " + currentMetadata.url,
                currentMetadata.serviceId
            )
        }
    }

    companion object {
        private const val RECOVERY_GRACE_MS = 8_000L
        private const val SURFACE_ERROR_RECOVERY_COOLDOWN_MS = 10_000L

        // Recoveries further apart than this are independent lags, not a failing recovery, so the
        // escalation only triggers on a burst.
        private const val BEHIND_LIVE_WINDOW_BURST_WINDOW_MS = 30_000L
        private const val BEHIND_LIVE_WINDOW_ESCALATION_COUNT = 3

        // A rebuild longer ago than this belongs to an unrelated lag, so only rebuilds that keep
        // coming are worth telling the user about.
        private const val BEHIND_LIVE_WINDOW_ESCALATION_RESET_MS = 2 * 60_000L
        private const val BEHIND_LIVE_WINDOW_ESCALATION_LIMIT = 3
    }
}
