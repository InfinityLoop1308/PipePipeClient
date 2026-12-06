package org.schabi.newpipe.util

import android.content.Context
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.stream.AudioStream

object AudioStreamDrcFilter {
    @JvmStatic
    fun filter(context: Context, streams: List<AudioStream>): List<AudioStream> {
        val enabled = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.youtube_drc_key), false)
        return filter(streams, enabled)
    }

    /** Apply after language selection; keep other languages available in the track menu. */
    @JvmStatic
    fun filter(streams: List<AudioStream>, enabled: Boolean): List<AudioStream> {
        val drcTracks = if (enabled) {
            streams.filter { it.isDrc }.map { it.audioTrackId }.toSet()
        } else {
            emptySet()
        }
        return streams.filter { it.isDrc == (enabled && it.audioTrackId in drcTracks) }
    }
}
