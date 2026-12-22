package org.schabi.newpipe.util.translate

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory LRU cache, request deduplication, and bounded concurrency pool for translations.
 * Avoids redundant network calls while scrolling feeds or reading live chat.
 */
object TranslateRepository {
    private const val TAG = "TranslateRepository"
    private const val MAX_CACHE_ENTRIES = 4000
    private const val MAX_CONCURRENT_REQUESTS = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val inFlight = ConcurrentHashMap<String, Deferred<TranslateResult?>>()

    private val cache: MutableMap<String, TranslateResult> = Collections.synchronizedMap(
        object : LinkedHashMap<String, TranslateResult>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, TranslateResult>,
            ): Boolean = size > MAX_CACHE_ENTRIES
        }
    )

    private fun cacheKey(text: String, config: TranslateConfig): String =
        "${config.provider.prefValue}|${config.targetLanguage}|${config.resolvedInstanceUrl()}|$text"

    /** Synchronous cache lookup for instant RecyclerView binds. */
    fun getCached(text: String, config: TranslateConfig): TranslateResult? {
        if (text.isBlank()) return TranslateResult(text)
        return cache[cacheKey(text, config)]
    }

    /** Returns cached translation or fetches via [TranslateApi] with deduplication and rate limiting. */
    suspend fun translate(text: String, config: TranslateConfig): Result<TranslateResult> {
        if (text.isBlank()) return Result.success(TranslateResult(text))
        val key = cacheKey(text, config)
        cache[key]?.let { return Result.success(it) }

        var lastError: Throwable? = null
        val deferred = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    semaphore.withPermit {
                        cache[key]?.let { return@withPermit it }
                        val res = TranslateApi.translate(text, config)
                        cache[key] = res
                        res
                    }
                } catch (e: Exception) {
                    lastError = e
                    Log.d(TAG, "Translation failed for provider=${config.provider}", e)
                    null
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        val value = deferred.await()
        return if (value != null) {
            Result.success(value)
        } else {
            Result.failure(lastError ?: RuntimeException("Translation failed"))
        }
    }

    /** Clears all cached translations. */
    @JvmStatic
    fun clear() {
        cache.clear()
    }
}
