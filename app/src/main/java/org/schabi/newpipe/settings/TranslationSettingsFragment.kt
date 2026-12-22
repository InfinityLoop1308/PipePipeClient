package org.schabi.newpipe.settings

import android.os.Bundle
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.schabi.newpipe.R
import org.schabi.newpipe.util.translate.TranslateRepository
import org.schabi.newpipe.util.translate.TranslateSession

/**
 * Settings for the built-in free translation tool.
 *
 * Users can choose their target language, pick a free translation backend (Google Translate web,
 * Lingva privacy proxy, or a custom LibreTranslate instance), toggle which screens display the
 * translate button, and clear the translation cache.
 */
class TranslationSettingsFragment : BasePreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResourceRegistry()

        val providerPref = findPreference<ListPreference>(getString(R.string.translate_provider_key))
        val instancePref = findPreference<EditTextPreference>(getString(R.string.translate_instance_url_key))
        val apiKeyPref = findPreference<EditTextPreference>(getString(R.string.translate_api_key_key))

        fun updateProviderDependents(providerValue: String?) {
            val isGoogle = providerValue == null || providerValue == "google"
            val isLibre = providerValue == "libre"
            instancePref?.isVisible = !isGoogle
            apiKeyPref?.isVisible = isLibre
        }

        updateProviderDependents(providerPref?.value)
        providerPref?.setOnPreferenceChangeListener { _, newValue ->
            updateProviderDependents(newValue as? String)
            TranslateSession.notifyConfigChanged()
            true
        }

        findPreference<ListPreference>(getString(R.string.translate_target_language_key))
            ?.setOnPreferenceChangeListener { _, _ ->
                TranslateSession.notifyConfigChanged()
                true
            }

        findPreference<ListPreference>(getString(R.string.translate_display_mode_key))
            ?.setOnPreferenceChangeListener { _, _ ->
                TranslateSession.notifyConfigChanged()
                true
            }

        findPreference<Preference>(getString(R.string.translate_clear_cache_key))
            ?.setOnPreferenceClickListener {
                TranslateRepository.clear()
                Toast.makeText(
                    context,
                    R.string.translate_cache_cleared_toast,
                    Toast.LENGTH_SHORT
                ).show()
                true
            }
    }
}
