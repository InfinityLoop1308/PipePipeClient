package org.schabi.newpipe.error

import androidx.annotation.StringRes
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AntiBotException
import org.schabi.newpipe.extractor.exceptions.AntiBotLoginRequiredException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * Builds the user-facing hints for [AntiBotException] and its subclasses, which name the
 * service or site that blocked the request.
 */
object AntiBotHints {

    /** Bound on the cause chain walk, as protection against unusual exception graphs. */
    private const val MAX_CAUSE_DEPTH = 16

    /**
     * @return the [AntiBotException] found in [throwable] or its causes, or null if there is none.
     * Errors often reach the UI wrapped in other exceptions, so the whole chain is searched.
     */
    @JvmStatic
    fun find(throwable: Throwable?): AntiBotException? {
        var current = throwable
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is AntiBotException) {
                return current
            }
            val cause = current.cause
            if (cause === current) {
                return null
            }
            current = cause
            depth++
        }
        return null
    }

    @StringRes
    @JvmStatic
    fun hintRes(exception: AntiBotException): Int = when (exception) {
        is ReCaptchaException -> R.string.anti_bot_captcha_hint
        is AntiBotLoginRequiredException -> R.string.anti_bot_login_hint
        else -> R.string.anti_bot_hint
    }

    /**
     * @return who blocked the request: the service named by the thrower, else the service
     * whose site the blocked url belongs to, else the site itself (requests to e.g. SponsorBlock
     * belong to no service), or null if it is unknown
     */
    @JvmStatic
    fun serviceName(exception: AntiBotException): String? {
        ServiceList.getById(exception.serviceId)?.let { return it.serviceInfo.name }
        val domain = ChallengeCookies.domainOf(exception.url) ?: return null
        return ServiceList.all().firstOrNull { service ->
            runCatching { ChallengeCookies.domainOf(service.baseUrl) }.getOrNull() == domain
        }?.serviceInfo?.name ?: domain
    }
}
