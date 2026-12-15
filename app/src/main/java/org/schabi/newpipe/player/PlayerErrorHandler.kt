package org.schabi.newpipe.player

import android.media.MediaCodec
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.exoplayer2.ExoPlaybackException
import com.google.android.exoplayer2.ParserException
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
import com.google.android.exoplayer2.mediacodec.MediaCodecRenderer.DecoderInitializationException
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException
import org.schabi.newpipe.R
import org.schabi.newpipe.error.ErrorInfo
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.error.UserAction
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.sabr.exception.SabrAttestationException
import org.schabi.newpipe.ktx.isNetworkRelated
import org.schabi.newpipe.player.PlayerError.CodecIssue
import org.schabi.newpipe.player.PlayerError.Type
import org.schabi.newpipe.player.datasource.SabrLogicException
import org.schabi.newpipe.util.InfoCache
import java.io.IOException

/** Owns playback recovery, engine error translation and when to surface a failure. */
class PlayerErrorHandler(private val player: Player) {
    private val recoveryHandler = Handler(Looper.getMainLooper())
    private var recovery: Recovery? = null

    private class Recovery(val itemId: String) {
        private var refreshed = false
        private var lastStatus: Int? = null

        fun recordAttempt(status: Int?) {
            // A timeout breaks the 403 streak but does not grant another URL refresh.
            if (status != null) refreshed = true
            lastStatus = status
        }

        fun repeatedRejection(status: Int, youtube: Boolean): Type? {
            if (!refreshed) return null
            return if (youtube && lastStatus == 403 && status == 403) Type.ANTI_BOT else Type.SOURCE
        }
    }

    fun onItemSynchronized(itemId: String) {
        val pending = recovery ?: return
        if (pending.itemId != itemId) clearRecoveryReport()
    }

    fun clearRecoveryReport() {
        recoveryHandler.removeCallbacksAndMessages(null)
        recovery = null
    }

    private fun recoverWithGracePeriod(error: PlayerError, httpStatus: Int? = null) {
        val item = player.playQueue?.item
        if (item == null) {
            clearRecoveryReport()
            ErrorUtil.createNotification(player.context, buildErrorInfo(error))
            return
        }
        // Repeated attempts must neither extend the deadline nor report the same stall twice.
        if (recovery?.itemId != item.uuid) {
            clearRecoveryReport()
            recovery = Recovery(item.uuid)
            val report = buildErrorInfo(error)
            recoveryHandler.postDelayed({
                if (player.playQueue?.item?.uuid == item.uuid) {
                    ErrorUtil.createNotification(player.context, report)
                } else {
                    clearRecoveryReport()
                }
            }, RECOVERY_GRACE_MS)
        }
        recovery?.recordAttempt(httpStatus)
        if (httpStatus != null) {
            // A rebuilt source would otherwise reuse the same cached, possibly expired URL.
            InfoCache.getInstance().removeInfo(item.serviceId, item.url, InfoItem.InfoType.STREAM)
        }
        player.setRecovery()
        player.reloadPlayQueueManager()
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

    fun onPlayerError(error: PlaybackException) {
        Log.e(Player.TAG, "ExoPlayer - onPlayerError() called with:", error)
        val causes = generateSequence(error.cause) { it.cause }.take(16).toList()
        val item = player.playQueue?.item
        val status = causes.filterIsInstance<InvalidResponseCodeException>().firstOrNull()
            ?.responseCode?.takeIf { it == 403 || it == 429 }
        val rejection = if (status != null && item != null && recovery?.itemId == item.uuid) {
            recovery?.repeatedRejection(status, item.serviceId == ServiceList.YouTube.serviceId)
        } else null
        val rejectedAgain = rejection != null
        val sabrLogicFailure = causes.any { it is SabrLogicException }
        val issue = when (error.errorCode) {
            ERROR_CODE_DECODING_FAILED, ERROR_CODE_FAILED_RUNTIME_CHECK -> codecIssue(error)
            else -> null
        }
        val type = when {
            causes.any { it is SabrAttestationException } -> Type.ANTI_BOT
            sabrLogicFailure -> Type.SOURCE
            rejection != null -> rejection
            status != null -> Type.SOURCE
            issue != null -> Type.RENDERER
            else -> classify(error, causes)
        }
        val failure = PlayerError(error.errorCode, error.errorCodeName, type, issue, error)
        val liveWindow = type == Type.LIVE_WINDOW
        if (!liveWindow) player.saveStreamProgressState()

        when {
            type == Type.ANTI_BOT || sabrLogicFailure -> terminate(failure)
            liveWindow -> {
                clearRecoveryReport()
                if (recoverFromBehindLiveWindow()) {
                    recordLiveWindowEscalation {
                        ErrorUtil.createNotification(player.context, buildErrorInfo(failure))
                    }
                }
            }
            rejectedAgain -> pauseAndReport(failure)
            status != null -> recoverWithGracePeriod(failure, status)
            type == Type.SURFACE_RELEASED -> {
                val now = System.currentTimeMillis()
                if (now - lastSurfaceErrorRecoveryMs > SURFACE_ERROR_RECOVERY_COOLDOWN_MS) {
                    lastSurfaceErrorRecoveryMs = now
                    recoverWithGracePeriod(failure)
                } else {
                    terminate(failure)
                }
            }
            else -> when (error.errorCode) {
                ERROR_CODE_IO_FILE_NOT_FOUND,
                ERROR_CODE_IO_NO_PERMISSION,
                ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> pauseAndReport(failure)

                ERROR_CODE_IO_UNSPECIFIED,
                ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                ERROR_CODE_IO_BAD_HTTP_STATUS,
                ERROR_CODE_TIMEOUT,
                ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                ERROR_CODE_UNSPECIFIED -> recoverWithGracePeriod(failure)

                else -> terminate(failure)
            }
        }
        player.listeners.onPlayerError(failure, liveWindow)
    }

    private fun pauseAndReport(error: PlayerError) {
        clearRecoveryReport()
        if (!player.exoPlayerIsNull() && player.playQueue != null) player.onBufferingFailed()
        ErrorUtil.createNotification(player.context, buildErrorInfo(error))
    }

    private fun terminate(error: PlayerError) {
        clearRecoveryReport()
        // Shutdown detaches the activity and clears playback metadata.
        val report = buildErrorInfo(error)
        val activity = if (error.type == Type.DECODER_INIT || error.codecIssue != null) {
            player.getParentActivity()
        } else null
        player.onPlaybackShutdown()
        if (activity != null) ErrorUtil.showDialog(activity, report)
        else ErrorUtil.createNotification(player.context, report)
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

    private fun classify(error: PlaybackException, causes: List<Throwable>): Type {
        if (causes.any { it is InvalidResponseCodeException }) return Type.SOURCE
        if (error.errorCode == ERROR_CODE_BEHIND_LIVE_WINDOW) return Type.LIVE_WINDOW
        if (error.errorCode == ERROR_CODE_DECODER_INIT_FAILED || causes.any { it is DecoderInitializationException }) {
            val released = causes.any {
                it is IllegalArgumentException && it.message?.contains("surface", ignoreCase = true) == true
            }
            return if (released) Type.SURFACE_RELEASED else Type.DECODER_INIT
        }
        if (causes.any { it is ParserException }) return Type.MEDIA_PARSING
        if (causes.any { it is MediaCodec.CodecException }) return Type.RENDERER
        return when (error.errorCode) {
            ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> Type.NETWORK
            ERROR_CODE_PARSING_CONTAINER_MALFORMED, ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            ERROR_CODE_PARSING_MANIFEST_MALFORMED, ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> Type.MEDIA_PARSING
            ERROR_CODE_DECODING_FAILED -> Type.RENDERER
            ERROR_CODE_IO_BAD_HTTP_STATUS, ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            ERROR_CODE_IO_FILE_NOT_FOUND, ERROR_CODE_IO_NO_PERMISSION,
            ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED, ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> Type.SOURCE
            else -> when {
                causes.any { it.isNetworkRelated } -> Type.NETWORK
                error is ExoPlaybackException && error.type == ExoPlaybackException.TYPE_RENDERER -> Type.RENDERER
                error is ExoPlaybackException && error.type == ExoPlaybackException.TYPE_SOURCE -> Type.SOURCE
                error.errorCode == ERROR_CODE_IO_UNSPECIFIED || causes.any { it is IOException } -> Type.SOURCE
                else -> Type.OTHER
            }
        }
    }

    private fun codecIssue(error: PlaybackException): CodecIssue? {
        val stack = Log.getStackTraceString(error)
        val context = player.context
        val prefs = player.prefs
        return when {
            stack.contains("setOutputSurface") && !prefs.getBoolean(
                context.getString(R.string.always_use_exoplayer_set_output_surface_workaround_key), false
            ) -> CodecIssue.OUTPUT_SURFACE
            (stack.contains("AsynchronousMediaCodecAdapter") || stack.contains("AsynchronousMediaCodecBufferEnqueuer")) &&
                !prefs.getBoolean(context.getString(R.string.disable_exoplayer_media_codec_async_queueing_key), false) ->
                CodecIssue.ASYNC_QUEUEING
            else -> null
        }
    }

    private fun buildErrorInfo(error: PlayerError): ErrorInfo {
        val currentMetadata = player.playQueue?.item ?: player.currentMetadata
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
