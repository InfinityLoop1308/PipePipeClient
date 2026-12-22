package org.schabi.newpipe.util.translate

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import java.util.Locale

enum class TranslateProvider(val prefValue: String) {
    GOOGLE("google"),
    LINGVA("lingva"),
    LIBRE("libre");

    companion object {
        fun fromPref(value: String?): TranslateProvider =
            entries.firstOrNull { it.prefValue == value } ?: GOOGLE
    }
}

enum class TranslateDisplayMode(val prefValue: String) {
    REPLACE("replace"),
    APPEND("append");

    companion object {
        fun fromPref(value: String?): TranslateDisplayMode =
            entries.firstOrNull { it.prefValue == value } ?: REPLACE
    }
}

enum class TranslateSurface {
    FEED,
    TITLE,
    DESCRIPTION,
    COMMENTS,
    CHAT,
    HEADERS
}

data class TranslateConfig(
    val enabled: Boolean,
    val targetLanguage: String,
    val provider: TranslateProvider,
    val displayMode: TranslateDisplayMode,
    val skipSameScript: Boolean,
    val autoTranslateFeed: Boolean,
    val showOnFeed: Boolean,
    val showOnTitle: Boolean,
    val showOnDescription: Boolean,
    val showOnComments: Boolean,
    val showOnChat: Boolean,
    val showOnHeaders: Boolean,
    val instanceUrl: String,
    val apiKey: String,
) {
    fun isSurfaceVisible(surface: TranslateSurface): Boolean {
        if (!enabled) return false
        return when (surface) {
            TranslateSurface.FEED -> showOnFeed
            TranslateSurface.TITLE -> showOnTitle
            TranslateSurface.DESCRIPTION -> showOnDescription
            TranslateSurface.COMMENTS -> showOnComments
            TranslateSurface.CHAT -> showOnChat
            TranslateSurface.HEADERS -> showOnHeaders
        }
    }

    fun resolvedInstanceUrl(): String {
        val trimmed = instanceUrl.trim().trimEnd('/')
        if (trimmed.isNotEmpty()) {
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
        return when (provider) {
            TranslateProvider.LINGVA -> "https://lingva.ml"
            TranslateProvider.LIBRE -> "https://libretranslate.com"
            TranslateProvider.GOOGLE -> "https://translate.googleapis.com"
        }
    }
}

object TranslateSettings {
    @JvmStatic
    fun read(context: Context): TranslateConfig {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val rawLang = prefs.getString(context.getString(R.string.translate_target_language_key), "en")
            ?: "en"
        val resolvedLang = resolveLanguageCode(rawLang)
        return TranslateConfig(
            enabled = prefs.getBoolean(context.getString(R.string.translate_enable_key), false),
            targetLanguage = resolvedLang,
            provider = TranslateProvider.fromPref(
                prefs.getString(context.getString(R.string.translate_provider_key), "google")
            ),
            displayMode = TranslateDisplayMode.fromPref(
                prefs.getString(context.getString(R.string.translate_display_mode_key), "replace")
            ),
            skipSameScript = prefs.getBoolean(
                context.getString(R.string.translate_skip_same_script_key), true
            ),
            autoTranslateFeed = prefs.getBoolean(
                context.getString(R.string.translate_auto_feed_key), false
            ),
            showOnFeed = prefs.getBoolean(
                context.getString(R.string.translate_show_on_feed_key), true
            ),
            showOnTitle = prefs.getBoolean(
                context.getString(R.string.translate_show_on_title_key), true
            ),
            showOnDescription = prefs.getBoolean(
                context.getString(R.string.translate_show_on_description_key), true
            ),
            showOnComments = prefs.getBoolean(
                context.getString(R.string.translate_show_on_comments_key), true
            ),
            showOnChat = prefs.getBoolean(
                context.getString(R.string.translate_show_on_chat_key), true
            ),
            showOnHeaders = prefs.getBoolean(
                context.getString(R.string.translate_show_on_headers_key), true
            ),
            instanceUrl = prefs.getString(
                context.getString(R.string.translate_instance_url_key), ""
            ).orEmpty(),
            apiKey = prefs.getString(
                context.getString(R.string.translate_api_key_key), ""
            ).orEmpty(),
        )
    }

    @JvmStatic
    fun resolveLanguageCode(raw: String): String {
        if (raw != "system") return raw
        val locale = Locale.getDefault()
        return when (locale.language) {
            "zh" -> {
                val script = locale.script
                val country = locale.country
                if (script == "Hant" || country == "TW" || country == "HK" || country == "MO") {
                    "zh-TW"
                } else {
                    "zh-CN"
                }
            }
            "iw" -> "he"
            "in" -> "id"
            "" -> "en"
            else -> locale.language
        }
    }

    @JvmStatic
    fun setTargetLanguage(context: Context, code: String) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit()
            .putString(context.getString(R.string.translate_target_language_key), code)
            .apply()
        TranslateSession.notifyConfigChanged()
    }

    @JvmStatic
    fun getLanguageDisplayName(context: Context, rawOrResolved: String): String {
        val names = context.resources.getStringArray(R.array.translate_language_names)
        val codes = context.resources.getStringArray(R.array.translate_language_codes)
        val idx = codes.indexOf(rawOrResolved)
        return if (idx in names.indices) names[idx] else rawOrResolved
    }

    @JvmStatic
    fun showLanguagePicker(context: Context, onSelected: Runnable? = null) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(R.string.translate_target_language_key)
        val current = prefs.getString(key, "en") ?: "en"
        val names = context.resources.getStringArray(R.array.translate_language_names)
        val codes = context.resources.getStringArray(R.array.translate_language_codes)
        val checked = codes.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(context)
            .setTitle(R.string.translate_target_language_title)
            .setSingleChoiceItems(names, checked) { dialog, which ->
                val chosenCode = codes[which]
                setTargetLanguage(context, chosenCode)
                Toast.makeText(
                    context,
                    context.getString(R.string.translate_language_changed_toast, names[which]),
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
                onSelected?.run()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
