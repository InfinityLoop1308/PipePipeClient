package org.schabi.newpipe.util.translate

import android.view.View
import androidx.lifecycle.MutableLiveData
import org.schabi.newpipe.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared in-memory toggle state for:
 * - Global "Translate all" (toolbar button on Home/Feed: drives titles, descriptions, comments,
 *   chat, related items, channels, and playlists)
 * - "Translate titles" (3-dot menu toggle: translates titles on feeds/kiosks/lists without
 *   touching comments, chat, or descriptions)
 * - Independent per-page scopes (channel, playlist, comments, related): inherit Global state
 *   when first opened, then toggle cleanly ON/OFF regardless of Global state!
 */
object TranslateSession {
    /** Global Translate All toggle controlled from the main toolbar. */
    @JvmField
    val globalTranslateAll = MutableLiveData(false)

    /** Separate titles-only toggle controlled from the 3-dot menu on Home/Kiosk. */
    @JvmField
    val titlesOnlyTranslate = MutableLiveData(false)

    /** Independent per-page scope overrides keyed by "channel:<url>", "playlist:<url>", etc. */
    private val scopeOverrides = ConcurrentHashMap<String, Boolean>()

    /** Whether live/VOD chat messages should be translated automatically. */
    @JvmField
    val chatTranslateEnabled = MutableLiveData(false)

    /** Bumped whenever global, titles-only, or any per-page scope changes. */
    @JvmField
    val scopeVersion = MutableLiveData(0)

    /** Bumped whenever target language, provider, or display mode changes. */
    @JvmField
    val configVersion = MutableLiveData(0)

    @JvmStatic
    fun channelScope(url: String?): String? =
        if (url.isNullOrBlank()) null else "channel:$url"

    @JvmStatic
    fun playlistScope(url: String?): String? =
        if (url.isNullOrBlank()) null else "playlist:$url"

    @JvmStatic
    fun commentsScope(url: String?): String? =
        if (url.isNullOrBlank()) null else "comments:$url"

    @JvmStatic
    fun relatedScope(url: String?): String? =
        if (url.isNullOrBlank()) null else "related:$url"

    /** Walks up the view tree to find an explicit translation scope tag (stamped by adapters & fragments). */
    @JvmStatic
    fun resolveScopeKey(view: View?): String? {
        var current: View? = view
        while (current != null) {
            val tag = current.getTag(R.id.translate_scope)
            if (tag is String && tag.isNotEmpty()) {
                return tag
            }
            val parent = current.parent
            current = if (parent is View) parent else null
        }
        return null
    }

    @JvmStatic
    fun isGlobalTranslateActive(config: TranslateConfig): Boolean =
        config.enabled && (config.autoTranslateFeed || globalTranslateAll.value == true)

    @JvmStatic
    fun isTitlesOnlyActive(config: TranslateConfig): Boolean =
        config.enabled && (titlesOnlyTranslate.value == true)

    /** Backwards-compatible helper used by unscoped title lists. */
    @JvmStatic
    fun isFeedTranslateActive(config: TranslateConfig): Boolean =
        isGlobalTranslateActive(config) || isTitlesOnlyActive(config)

    @JvmStatic
    fun isScopeActive(scopeKey: String?, config: TranslateConfig): Boolean {
        if (!config.enabled) return false
        if (scopeKey != null) {
            val override = scopeOverrides[scopeKey]
            if (override != null) return override
            return isGlobalTranslateActive(config)
        }
        return isGlobalTranslateActive(config) || isTitlesOnlyActive(config)
    }

    @JvmStatic
    fun isViewAutoTranslate(view: View?, config: TranslateConfig): Boolean =
        isScopeActive(resolveScopeKey(view), config)

    @JvmStatic
    fun toggleGlobalTranslateAll(): Boolean {
        val next = !(globalTranslateAll.value == true)
        globalTranslateAll.value = next
        // Global Translate All drives chat too (while comments/channels/playlists/related
        // have independent per-page overrides that fall back to Global when untouched)
        chatTranslateEnabled.value = next
        bumpScopeVersion()
        return next
    }

    @JvmStatic
    fun toggleTitlesOnly(): Boolean {
        val next = !(titlesOnlyTranslate.value == true)
        titlesOnlyTranslate.value = next
        bumpScopeVersion()
        return next
    }

    /** Backwards-compatible alias. */
    @JvmStatic
    fun toggleFeedTranslate(): Boolean = toggleGlobalTranslateAll()

    @JvmStatic
    fun toggleScope(scopeKey: String, config: TranslateConfig): Boolean {
        val current = isScopeActive(scopeKey, config)
        val next = !current
        scopeOverrides[scopeKey] = next
        bumpScopeVersion()
        return next
    }

    @JvmStatic
    fun isChatTranslateEnabled(): Boolean = chatTranslateEnabled.value == true

    @JvmStatic
    fun toggleChatTranslate(): Boolean {
        val next = !isChatTranslateEnabled()
        chatTranslateEnabled.value = next
        return next
    }

    @JvmStatic
    fun bumpScopeVersion() {
        scopeVersion.postValue((scopeVersion.value ?: 0) + 1)
    }

    @JvmStatic
    fun notifyConfigChanged() {
        configVersion.postValue((configVersion.value ?: 0) + 1)
        bumpScopeVersion()
    }
}
