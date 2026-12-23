package org.schabi.newpipe.util.dearrow

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import org.schabi.newpipe.R
import java.util.Locale

/**
 * The videos and channels the user asked DeArrow to leave alone.
 *
 * A channel is stored as `url␟name␟display name`, url and name normalised. It is matched on the
 * URL, and on the name only when the row or the entry has no URL, as several list rows do not.
 */
class DeArrowExclusions(val videos: Set<String>, val channels: Set<String>) {
    fun isVideoExcluded(videoId: String?) = videoId != null && videoId in videos

    fun isChannelExcluded(url: String?, name: String?): Boolean {
        val normalizedUrl = normalizeUrl(url)
        val normalizedName = normalizeName(name)
        return channels.any { isSameChannel(it, normalizedUrl, normalizedName) }
    }

    companion object {
        private const val SEPARATOR = "\u001F"
        private const val LABELS_SUFFIX = "_labels"

        @JvmField
        val NONE = DeArrowExclusions(emptySet(), emptySet())

        fun read(context: Context) = DeArrowExclusions(
            prefs(context).getStringSet(videosKey(context), null).orEmpty(),
            prefs(context).getStringSet(channelsKey(context), null).orEmpty(),
        )

        @JvmStatic
        fun setVideoExcluded(context: Context, videoId: String, title: String?, excluded: Boolean) {
            val prefs = prefs(context)
            val key = videosKey(context)
            val videos = prefs.getStringSet(key, null).orEmpty().toMutableSet()
            val labels = prefs.getStringSet(key + LABELS_SUFFIX, null).orEmpty()
                .filterTo(HashSet()) { field(it, 0) != videoId }
            if (excluded) {
                videos += videoId
                labels += videoId + SEPARATOR + title.orEmpty()
            } else {
                videos -= videoId
            }
            prefs.edit().putStringSet(key, videos).putStringSet(key + LABELS_SUFFIX, labels)
                .apply()
        }

        @JvmStatic
        fun setChannelExcluded(context: Context, url: String?, name: String?, excluded: Boolean) {
            val normalizedUrl = normalizeUrl(url)
            val normalizedName = normalizeName(name)
            if (normalizedUrl == null && normalizedName == null) return
            val prefs = prefs(context)
            val channels = prefs.getStringSet(channelsKey(context), null).orEmpty()
                .filterNotTo(HashSet()) { isSameChannel(it, normalizedUrl, normalizedName) }
            if (excluded) {
                channels += listOf(normalizedUrl, normalizedName, name)
                    .joinToString(SEPARATOR) { it.orEmpty() }
            }
            prefs.edit().putStringSet(channelsKey(context), channels).apply()
        }

        /** Removes stored channel entries and video ids, as returned by [read]. */
        fun remove(context: Context, channels: Collection<String>, videos: Collection<String>) {
            val prefs = prefs(context)
            prefs.edit().putStringSet(channelsKey(context),
                prefs.getStringSet(channelsKey(context), null).orEmpty() - channels.toSet())
                .apply()
            videos.forEach { setVideoExcluded(context, it, null, false) }
        }

        fun channelLabel(entry: String) =
            (2 downTo 0).firstNotNullOfOrNull { field(entry, it) } ?: entry

        fun videoLabel(context: Context, videoId: String) =
            prefs(context).getStringSet(videosKey(context) + LABELS_SUFFIX, null).orEmpty()
                .firstOrNull { field(it, 0) == videoId }?.let { field(it, 1) } ?: videoId

        /** Rebinds every list under [view], so an exclusion shows without scrolling away. */
        @JvmStatic
        fun rebindLists(view: View?) {
            when (view) {
                is RecyclerView -> view.adapter?.notifyDataSetChanged()
                is ViewGroup -> view.children.forEach(::rebindLists)
            }
        }

        private fun isSameChannel(entry: String, url: String?, name: String?): Boolean {
            val entryUrl = field(entry, 0)
            return if (entryUrl != null && url != null) entryUrl == url
            else name != null && field(entry, 1) == name
        }

        private fun field(entry: String, index: Int) =
            entry.split(SEPARATOR).getOrNull(index)?.takeIf { it.isNotEmpty() }

        /** Drops the scheme, `www.`/`m.` and trailing slashes so equal channels compare equal. */
        private fun normalizeUrl(url: String?): String? {
            var out = url?.trim()?.substringAfter("://") ?: return null
            if (out.startsWith("www.") || out.startsWith("m.")) out = out.substringAfter('.')
            return out.trimEnd('/').lowercase(Locale.US).ifEmpty { null }
        }

        private fun normalizeName(name: String?) =
            name?.trim()?.lowercase(Locale.US)?.ifEmpty { null }

        private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
        private fun videosKey(context: Context) =
            context.getString(R.string.dearrow_excluded_videos_key)
        private fun channelsKey(context: Context) =
            context.getString(R.string.dearrow_excluded_channels_key)
    }
}
