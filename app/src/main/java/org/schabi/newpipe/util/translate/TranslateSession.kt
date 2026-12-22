package org.schabi.newpipe.util.translate

import androidx.lifecycle.MutableLiveData

/**
 * Shared in-memory toggle state for bulk translation modes (chat tab + fullscreen side chat panel,
 * comments "translate all", and feed auto-translate overrides).
 */
object TranslateSession {
    /** Whether live/VOD chat messages should be translated automatically. */
    @JvmField
    val chatTranslateEnabled = MutableLiveData(false)

    /** Whether visible comments in the current session should be translated automatically. */
    @JvmField
    val commentsTranslateAll = MutableLiveData(false)

    /** Runtime toggle for translating feeds/lists from the toolbar without editing Settings. */
    @JvmField
    val feedTranslateOverride = MutableLiveData(false)

    /** Bumped whenever target language, provider, or display mode changes. */
    @JvmField
    val configVersion = MutableLiveData(0)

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
    fun isFeedTranslateActive(config: TranslateConfig): Boolean =
        config.enabled && (config.autoTranslateFeed || feedTranslateOverride.value == true)

    @JvmStatic
    fun toggleFeedTranslate(): Boolean {
        val next = !(feedTranslateOverride.value == true)
        feedTranslateOverride.value = next
        return next
    }

    @JvmStatic
    fun notifyConfigChanged() {
        configVersion.postValue((configVersion.value ?: 0) + 1)
    }
}
