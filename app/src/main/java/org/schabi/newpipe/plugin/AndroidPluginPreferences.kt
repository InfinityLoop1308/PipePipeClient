package org.schabi.newpipe.plugin

import android.content.Context
import android.content.SharedPreferences
import org.schabi.newpipe.extractor.plugin.PluginPreferences
import org.schabi.newpipe.extractor.plugin.PluginSetting
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [PluginPreferences] backed by a SharedPreferences file private to one plugin.
 * The plugin settings screen writes to the same file, so plugins see changes immediately.
 */
class AndroidPluginPreferences(
    context: Context,
    pluginId: String,
    settings: List<PluginSetting> = emptyList()
) : PluginPreferences {

    /** Defaults declared in plugin.json, the same ones the settings screen shows. */
    private val declaredDefaults: Map<String, String?> =
        settings.associate { it.key to it.defaultValue }

    /** Settings with a fixed list of values, used to drop values a plugin update removed. */
    private val choices: Map<String, PluginSetting> = settings
        .filter { it.type == PluginSetting.Type.SELECT || it.type == PluginSetting.Type.MULTISELECT }
        .associateBy { it.key }

    val sharedPreferences: SharedPreferences =
        context.getSharedPreferences(fileName(pluginId), Context.MODE_PRIVATE)

    private val listeners = CopyOnWriteArrayList<PluginPreferences.ChangeListener>()

    // SharedPreferences keeps only a weak reference, so hold a strong one here
    private val bridge = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null) {
            listeners.forEach { listener ->
                // a misbehaving plugin listener must not crash the settings screen
                runCatching { listener.onChanged(key) }
            }
        }
    }

    init {
        sharedPreferences.registerOnSharedPreferenceChangeListener(bridge)
    }

    override fun getString(key: String): String? {
        val value = sharedPreferences.getString(key, declaredDefaults[key])
        val setting = choices[key] ?: return value
        return if (setting.hasValue(value)) value else setting.defaultValue
    }

    override fun getStringSet(key: String): Set<String> {
        val setting = choices[key]
        val value = sharedPreferences.getStringSet(key, null)
            ?: return setting?.defaultValues?.toSet() ?: emptySet()
        // SharedPreferences forbids modifying the returned set, so always copy it
        return if (setting == null) value.toSet() else value.filterTo(HashSet()) { setting.hasValue(it) }
    }

    override fun getBoolean(key: String): Boolean =
        sharedPreferences.getBoolean(key, declaredDefaults[key]?.toBoolean() ?: false)

    override fun putString(key: String, value: String?) {
        sharedPreferences.edit().putString(key, value).apply()
    }

    override fun putBoolean(key: String, value: Boolean) {
        sharedPreferences.edit().putBoolean(key, value).apply()
    }

    override fun putStringSet(key: String, value: Set<String>) {
        sharedPreferences.edit().putStringSet(key, HashSet(value)).apply()
    }

    override fun addChangeListener(listener: PluginPreferences.ChangeListener) {
        listeners.add(listener)
    }

    companion object {
        fun fileName(pluginId: String) = "plugin_$pluginId"
    }
}
