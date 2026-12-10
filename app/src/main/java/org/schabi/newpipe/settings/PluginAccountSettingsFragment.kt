package org.schabi.newpipe.settings

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import androidx.preference.MultiSelectListPreference
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.DialogEditTextBinding
import org.schabi.newpipe.extractor.plugin.PluginLogin
import org.schabi.newpipe.plugin.AndroidPluginPreferences
import org.schabi.newpipe.plugin.PluginManager
import org.schabi.newpipe.util.LoginSessions
import org.schabi.newpipe.views.PluginLoginWebViewActivity

class PluginAccountSettingsFragment : BaseAccountSettingsFragment() {

    private lateinit var loginConfig: PluginLogin
    private var cookieAccount: LoginSessions.Account? = null

    private val serviceId: Int
        get() = requireArguments().getInt(ARG_SERVICE_ID)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val manifest = requireNotNull(PluginManager.getLoadedManifest(serviceId))
        loginConfig = requireNotNull(manifest.login)
        cookieAccount = LoginSessions.plugin(requireContext(), manifest)
        preferenceManager.sharedPreferencesName = AndroidPluginPreferences.fileName(manifest.pluginId)
        super.onCreatePreferences(savedInstanceState, rootKey)
        preferenceScreen.title = manifest.name
        loginConfig.title?.takeIf { it.isNotBlank() }?.let { login.title = it }
        login.summary = loginConfig.summary
        if (loginConfig.type == PluginLogin.Type.TOKEN) {
            if (loginConfig.title.isNullOrBlank()) {
                login.setTitle(R.string.plugin_token_title)
            }
            if (loginConfig.summary == null) {
                login.setSummary(R.string.plugin_token_summary)
            }
            requirePreference(R.string.plugin_override_cookies_key).isVisible = false
            requirePreference(R.string.plugin_override_cookies_value_key).isVisible = false
        }
        val functions = loginConfig.functions
        if (functions.isNotEmpty()) {
            preferenceScreen.addPreference(
                MultiSelectListPreference(preferenceManager.context).apply {
                    key = PluginLogin.FUNCTIONS_KEY
                    setTitle(R.string.cookie_functions_title)
                    entries = functions.map { it.title }.toTypedArray()
                    entryValues = functions.map { it.value }.toTypedArray()
                    setDefaultValue(functions.map { it.value }.toSet())
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                }
            )
        }
    }

    override fun getPreferenceResource(): Int = R.xml.account_settings_plugin

    override fun getLoginActivityClass(): Class<*> = PluginLoginWebViewActivity::class.java

    override fun createLoginIntent(): Intent = super.createLoginIntent()
        .putExtra(PluginLoginWebViewActivity.EXTRA_SERVICE_ID, serviceId)

    override fun getAccountPreferences(): SharedPreferences =
        requireNotNull(preferenceManager.sharedPreferences)

    override fun getCookiesKey(): String = loginConfig.key

    override fun getOverrideSwitchKey(): String = PluginLogin.OVERRIDE_ENABLED_KEY

    override fun getOverrideValueKey(): String = PluginLogin.OVERRIDE_VALUE_KEY

    override fun shouldCheckOverrideKeys(): Boolean = loginConfig.type == PluginLogin.Type.COOKIE

    override fun onLoginClicked() {
        if (loginConfig.type == PluginLogin.Type.COOKIE) {
            super.onLoginClicked()
            return
        }
        val binding = DialogEditTextBinding.inflate(layoutInflater)
        binding.dialogEditText.apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(accountPreferences.getString(cookiesKey, ""))
            setSelection(text?.length ?: 0)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(login.title)
            .setMessage(login.summary)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                accountPreferences.edit {
                    putString(cookiesKey, binding.dialogEditText.text.toString().trim())
                }
                onLoginSuccess()
            }
            .show()
    }

    override fun updateLoginLogoutState() {
        super.updateLoginLogoutState()
        // A saved token remains editable without logging out first.
        if (loginConfig.type == PluginLogin.Type.TOKEN) {
            login.isEnabled = true
        }
    }

    override fun handleLoginResult(data: Intent?) {
        // The login activity already stored the cookies in the plugin's preferences.
        onLoginSuccess()
    }

    override fun performLogout() {
        accountPreferences.edit { putString(cookiesKey, "") }
        cookieAccount?.let { LoginSessions.onLogout(requireContext(), it) }
        onLogoutSuccess()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        super.onSharedPreferenceChanged(sharedPreferences, key)
        if (key == PluginLogin.FUNCTIONS_KEY) {
            refreshAccountDependentState()
        }
    }

    override fun onResume() {
        super.onResume()
        accountPreferences.registerOnSharedPreferenceChangeListener(this)
        updateLoginLogoutState()
    }

    override fun onPause() {
        accountPreferences.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    companion object {
        internal const val ARG_SERVICE_ID = "service_id"

        fun newInstance(serviceId: Int) = PluginAccountSettingsFragment().apply {
            arguments = Bundle().apply { putInt(ARG_SERVICE_ID, serviceId) }
        }
    }
}
