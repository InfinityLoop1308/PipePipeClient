package org.schabi.newpipe.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import org.schabi.newpipe.R
import org.schabi.newpipe.util.dearrow.DeArrowExclusions
import org.schabi.newpipe.util.dearrow.DeArrowImages
import org.schabi.newpipe.util.dearrow.DeArrowRepository

/**
 * Settings for DeArrow, the crowdsourced replacement for clickbait titles and thumbnails.
 *
 * Every switch depends on the master toggle, which is off by default: an untouched install makes
 * no DeArrow request at all.
 */
class DeArrowSettingsFragment : BasePreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResourceRegistry()

        findPreference<Preference>(getString(R.string.dearrow_home_page_key))
            ?.setOnPreferenceClickListener {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.dearrow_homepage_url)))
                )
                true
            }

        findPreference<Preference>(getString(R.string.dearrow_clear_cache_key))
            ?.setOnPreferenceClickListener {
                DeArrowRepository.clear()
                DeArrowImages.clear()
                Toast.makeText(context, R.string.dearrow_cache_cleared_toast, Toast.LENGTH_SHORT)
                    .show()
                true
            }

        findPreference<Preference>(getString(R.string.dearrow_exclusions_key))
            ?.setOnPreferenceClickListener {
                showExclusions()
                true
            }
    }

    /** Lists the excluded channels and videos; the ticked ones are removed. */
    private fun showExclusions() {
        val context = requireContext()
        val exclusions = DeArrowExclusions.read(context)
        val channels = exclusions.channels.toList()
        val videos = exclusions.videos.toList()
        if (channels.isEmpty() && videos.isEmpty()) {
            Toast.makeText(context, R.string.dearrow_exclusions_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = channels.map { DeArrowExclusions.channelLabel(it) } +
            videos.map { DeArrowExclusions.videoLabel(context, it) }
        val checked = BooleanArray(labels.size)
        AlertDialog.Builder(context)
            .setTitle(R.string.dearrow_exclusions_title)
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.delete) { _, _ ->
                DeArrowExclusions.remove(context,
                    channels.filterIndexed { i, _ -> checked[i] },
                    videos.filterIndexed { i, _ -> checked[channels.size + i] })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
