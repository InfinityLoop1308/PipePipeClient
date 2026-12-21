package org.schabi.newpipe.local.feed.service

import org.schabi.newpipe.error.ErrorInfo

/** Keep channel failures only until the first success, and collect optional warnings separately. */
class FeedResultsHolder(private val collectWarnings: Boolean) {
    private var hasSuccess = false
    private val failures = mutableListOf<Throwable>()
    private val warnings = mutableListOf<Throwable>()

    val errorsIfAllFailed: List<Throwable> get() = failures
    val parsingWarnings: List<Throwable> get() = warnings

    fun recordSuccess(info: FeedUpdateInfo) {
        hasSuccess = true
        failures.clear()
        if (!collectWarnings) return

        for (error in info.errors) {
            if (warnings.size >= ErrorInfo.MAX_STACK_TRACES) break
            warnings.add(FeedLoadService.RequestException(info.uid, "${info.serviceId}:${info.url}", error))
        }
    }

    fun recordFailure(error: Throwable) {
        if (!hasSuccess && failures.size < ErrorInfo.MAX_STACK_TRACES) failures.add(error)
    }
}
