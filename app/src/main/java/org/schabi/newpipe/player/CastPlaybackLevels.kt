package org.schabi.newpipe.player

import android.view.View
import org.schabi.newpipe.cast.CastProtocol
import kotlin.math.roundToInt

/** Temporary output overrides for this player. A socket closing must never raise the volume. */
class CastPlaybackLevels(private val player: Player) {
    private var localMuted: Boolean? = null
    private var unmutedVolume = 1f
    private var incomingCastItem: String? = null
    private var localSelection: String? = null

    val volume: Int
        get() = if (player.isMuted()) 0 else (unmutedVolume * 100).roundToInt()

    fun setVolumePercent(percent: Int) {
        if (localMuted == null) localMuted = player.isMuted()
        if (percent > 0) unmutedVolume = percent.coerceAtMost(100) / 100f
        applyVolume(if (percent <= 0) 0f else unmutedVolume)
    }

    /** A local mute button press remains a local preference even during remote control. */
    fun toggleMuteIfOverridden(): Boolean {
        if (localMuted == null) return false
        val mute = !player.isMuted()
        localMuted = mute
        applyVolume(if (mute) 0f else unmutedVolume)
        return true
    }

    private fun applyVolume(level: Float) {
        val wasMuted = player.isMuted()
        player.audioReactor.setPlaybackVolume(level)
        if (wasMuted != player.isMuted()) {
            player.clickController.setMuteButton(player.binding.switchMute, player.isMuted())
            player.notifyPlaybackUpdateToListeners()
        }
    }

    var brightness: Int = 100
        set(value) {
            val level = value.coerceIn(CastProtocol.MIN_BRIGHTNESS, 100)
            if (field == level) return
            field = level
            player.binding.videoDimmer.apply {
                alpha = (100 - level) / 100f
                visibility = if (level == 100) View.GONE else View.VISIBLE
            }
        }

    // Queues are cloned on the way through the activity and service. Slot UUIDs survive cloning.
    fun expectCastItem(uuid: String) {
        incomingCastItem = uuid
    }

    /** Called after stopping the old player, so restoring local levels cannot amplify its audio. */
    fun startPlayback(uuid: String?, previousUuid: String?, muted: Boolean): Float {
        localSelection = null
        val keep = uuid != null && (uuid == incomingCastItem || uuid == previousUuid)
        incomingCastItem = null
        val restoreMuted = if (keep) null else clearOverrides()
        if (restoreMuted != null && restoreMuted != muted) {
            player.clickController.setMuteButton(player.binding.switchMute, restoreMuted)
        }
        return if (restoreMuted ?: muted) 0f else unmutedVolume
    }

    // A selection within the queue reuses ExoPlayer. Wait for the selected item to actually start.
    fun onLocalSelection(uuid: String?) {
        if (localMuted != null || brightness != 100) localSelection = uuid
    }

    fun onItemChanged(uuid: String) {
        if (localSelection != uuid) return
        localSelection = null
        clearOverrides()?.let { applyVolume(if (it) 0f else 1f) }
    }

    private fun clearOverrides(): Boolean? {
        brightness = 100
        val muted = localMuted
        localMuted = null
        unmutedVolume = 1f
        return muted
    }
}
