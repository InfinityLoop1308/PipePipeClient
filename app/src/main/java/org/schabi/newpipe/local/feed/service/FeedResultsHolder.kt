package org.schabi.newpipe.local.feed.service

/** Collect failures only while the entire refresh could still be a failure. */
class FeedResultsHolder {
    private var hasSuccess = false
    private val failures = mutableListOf<Throwable>()

    val errorsIfAllFailed: List<Throwable> get() = failures

    fun recordSuccess() {
        hasSuccess = true
        failures.clear()
    }

    fun recordFailure(error: Throwable) {
        if (!hasSuccess) failures.add(error)
    }
}
