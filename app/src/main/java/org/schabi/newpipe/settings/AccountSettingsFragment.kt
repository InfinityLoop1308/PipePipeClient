package org.schabi.newpipe.settings

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.CookieSyncManager
import android.widget.Toast
import androidx.preference.Preference
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.util.LoginSessions

class AccountSettingsFragment : BasePreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.account_settings)

        val clearWebViewCookies = findPreference<Preference>("clear_webview_cookies")
        // Keep account entries together, ahead of the clear-data category.
        clearWebViewCookies?.parent?.order = Int.MAX_VALUE
        addPluginAccounts()
        clearWebViewCookies?.setOnPreferenceClickListener {
            clearWebViewCookies()
            true
        }
    }

    private fun addPluginAccounts() {
        for (service in ServiceList.all()) {
            val manifest = PluginManager.getLoadedManifest(service.serviceId) ?: continue
            if (manifest.login == null) continue

            val preference = preferenceManager.createPreferenceScreen(preferenceManager.context).apply {
                key = "plugin_account_${manifest.pluginId}"
                title = manifest.name
                order = preferenceScreen.preferenceCount - 1
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                fragment = PluginAccountSettingsFragment::class.java.name
                extras.putInt(PluginAccountSettingsFragment.ARG_SERVICE_ID, service.serviceId)
            }
            preferenceScreen.addPreference(preference)
        }
    }

    private fun clearWebViewCookies() {
        CookieSyncManager.createInstance(requireContext())
        LoginSessions.logoutAll(requireContext())
        val cookieManager = CookieManager.getInstance()
        cookieManager.removeAllCookies {
            context?.let {
                Toast.makeText(it, R.string.webview_cookies_cleared, Toast.LENGTH_SHORT).show()
            }
        }
        cookieManager.flush()
    }
}
