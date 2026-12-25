package org.schabi.newpipe.player

import android.view.View
import org.schabi.newpipe.cast.CastProtocol
import kotlin.math.roundToInt

/** Levels belong to the Player, surviving queue and ExoPlayer changes but not a new session. */
class CastPlaybackLevels(private val player: Player) {
    var unmutedVolume = 1f
        private set

    val volume: Int
        get() = if (player.isMuted()) 0 else (unmutedVolume * 100).roundToInt()

    fun setVolumePercent(percent: Int) {
        if (percent > 0) unmutedVolume = percent.coerceAtMost(100) / 100f
        applyVolume(if (percent <= 0) 0f else unmutedVolume)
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
}
