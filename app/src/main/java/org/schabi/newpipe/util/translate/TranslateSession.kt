package org.schabi.newpipe.util.translate

import android.view.View
import androidx.lifecycle.MutableLiveData
import org.schabi.newpipe.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared in-memory toggle state for:
 * - Global "Translate all" (applies across Home, Recommended, Lives, Top 100, Search,
 *   Video Detail, Title, Description, Comments, Chat, Related items, etc.)
 * - Independent per-channel and per-playlist scopes (inherit global state when first opened,
 *   then toggle independently without affecting Home!)
 */
object TranslateSession {
    /** Global Translate All toggle controlled from the main toolbar / overflow menu. */
    @JvmField
    val globalTranslateAll = MutableLiveData(false)

    /** Independent per-page scope overrides (e.g. "channel:<url>" or "playlist:<url>"). */
    private val scopeOverrides = ConcurrentHashMap<String, Boolean>()

    /** Whether live/VOD chat messages should be translated automatically. */
    @JvmField
    val chatTranslateEnabled = MutableLiveData(false)

    /** Whether visible comments in the current session should be translated automatically. */
    @JvmField
    val commentsTranslateAll = MutableLiveData(false)

    /** Bumped whenever global translate or any channel/playlist scope changes. */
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

    /** Walks up the view tree to find an enclosing channel or playlist translation scope. */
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
    fun isFeedTranslateActive(config: TranslateConfig): Boolean =
        isGlobalTranslateActive(config)

    @JvmStatic
    fun isScopeActive(scopeKey: String?, config: TranslateConfig): Boolean {
        if (!config.enabled) return false
        if (scopeKey != null) {
            val override = scopeOverrides[scopeKey]
            if (override != null) return override
        }
        return isGlobalTranslateActive(config)
    }

    @JvmStatic
    fun isViewAutoTranslate(view: View?, config: TranslateConfig): Boolean =
        isScopeActive(resolveScopeKey(view), config)

    @JvmStatic
    fun toggleGlobalTranslateAll(): Boolean {
        val next = !(globalTranslateAll.value == true)
        globalTranslateAll.value = next
        // Global Translate All drives comments and chat together too
        commentsTranslateAll.value = next
        chatTranslateEnabled.value = next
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
    fun isCommentsTranslateAll(): Boolean = commentsTranslateAll.value == true

    @JvmStatic
    fun toggleCommentsTranslateAll(): Boolean {
        val next = !isCommentsTranslateAll()
        commentsTranslateAll.value = next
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
