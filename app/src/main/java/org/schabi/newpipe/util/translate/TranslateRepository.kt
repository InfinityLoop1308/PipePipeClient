package org.schabi.newpipe.util.translate

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory LRU cache, request deduplication, micro-batching, and bounded concurrency pool
 * for translations.
 *
 * Short strings arriving within [BATCH_WINDOW_MS] for Google Translate are automatically grouped
 * into a single HTTP request (up to [MAX_BATCH_SIZE] strings at once), making feeds, related
 * items, comments, and live chat bursts dramatically faster while using less data.
 */
object TranslateRepository {
    private const val TAG = "TranslateRepository"
    private const val MAX_CACHE_ENTRIES = 8000
    private const val MAX_CONCURRENT_REQUESTS = 6
    private const val BATCH_WINDOW_MS = 30L
    private const val MAX_BATCH_SIZE = 25
    private const val MAX_BATCH_ITEM_CHARS = 500

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val semaphore = Semaphore(MAX_CONCURRENT_REQUESTS)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<Result<TranslateResult>>>()

    private class PendingItem(
        val text: String,
        val cacheKey: String,
        val deferred: CompletableDeferred<Result<TranslateResult>>,
    )

    private class BatchBucket(val config: TranslateConfig) {
        val items = ArrayList<PendingItem>()
        var flushJob: Job? = null
    }

    private val batchLock = Any()
    private val batchBuckets = HashMap<String, BatchBucket>()

    private val cache: MutableMap<String, TranslateResult> = Collections.synchronizedMap(
        object : LinkedHashMap<String, TranslateResult>(128, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, TranslateResult>,
            ): Boolean = size > MAX_CACHE_ENTRIES
        }
    )

    private fun configKey(config: TranslateConfig): String =
        "${config.provider.prefValue}|${config.targetLanguage}|${config.resolvedInstanceUrl()}"

    private fun cacheKey(text: String, config: TranslateConfig): String =
        "${configKey(config)}|$text"

    /** Synchronous cache lookup for instant RecyclerView binds. */
    fun getCached(text: String, config: TranslateConfig): TranslateResult? {
        if (text.isBlank()) return TranslateResult(text)
        return cache[cacheKey(text, config)]
    }

    /** Returns cached translation or fetches via [TranslateApi] with batching & deduplication. */
    suspend fun translate(text: String, config: TranslateConfig): Result<TranslateResult> {
        if (text.isBlank()) return Result.success(TranslateResult(text))
        val key = cacheKey(text, config)
        cache[key]?.let { return Result.success(it) }

        val newDeferred = CompletableDeferred<Result<TranslateResult>>()
        val existing = inFlight.putIfAbsent(key, newDeferred)
        if (existing != null) {
            return existing.await()
        }

        val canBatch = config.provider == TranslateProvider.GOOGLE && text.length <= MAX_BATCH_ITEM_CHARS
        if (canBatch) {
            enqueueBatchItem(PendingItem(text, key, newDeferred), config)
        } else {
            scope.launch {
                val result = runSingle(text, key, config)
                inFlight.remove(key)
                newDeferred.complete(result)
            }
        }
        return newDeferred.await()
    }

    private fun enqueueBatchItem(item: PendingItem, config: TranslateConfig) {
        val bucketId = configKey(config)
        var immediateBatch: Pair<TranslateConfig, List<PendingItem>>? = null
        synchronized(batchLock) {
            val bucket = batchBuckets.getOrPut(bucketId) { BatchBucket(config) }
            bucket.items.add(item)
            if (bucket.items.size >= MAX_BATCH_SIZE) {
                bucket.flushJob?.cancel()
                bucket.flushJob = null
                val batch = ArrayList(bucket.items)
                bucket.items.clear()
                batchBuckets.remove(bucketId)
                immediateBatch = bucket.config to batch
            } else if (bucket.flushJob == null) {
                bucket.flushJob = scope.launch {
                    delay(BATCH_WINDOW_MS)
                    val flushed = synchronized(batchLock) {
                        val b = batchBuckets.remove(bucketId) ?: return@synchronized null
                        if (b.items.isEmpty()) return@synchronized null
                        b.config to ArrayList(b.items)
                    }
                    if (flushed != null) {
                        executeBatch(flushed.first, flushed.second)
                    }
                }
            }
        }
        immediateBatch?.let { (cfg, batch) ->
            scope.launch { executeBatch(cfg, batch) }
        }
    }

    private suspend fun executeBatch(config: TranslateConfig, batch: List<PendingItem>) {
        if (batch.size == 1) {
            val single = batch[0]
            val res = runSingle(single.text, single.cacheKey, config)
            inFlight.remove(single.cacheKey)
            single.deferred.complete(res)
            return
        }

        val batchResults = try {
            semaphore.withPermit {
                TranslateApi.translateBatch(batch.map { it.text }, config)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Batch translation failed (${batch.size} items), falling back to single", e)
            null
        }

        if (batchResults != null && batchResults.size == batch.size) {
            for (i in batch.indices) {
                val item = batch[i]
                val res = batchResults[i]
                cache[item.cacheKey] = res
                inFlight.remove(item.cacheKey)
                item.deferred.complete(Result.success(res))
            }
        } else {
            // Safe parallel fallback if batch endpoint fails or mismatches count
            for (item in batch) {
                scope.launch {
                    val res = runSingle(item.text, item.cacheKey, config)
                    inFlight.remove(item.cacheKey)
                    item.deferred.complete(res)
                }
            }
        }
    }

    private suspend fun runSingle(
        text: String,
        key: String,
        config: TranslateConfig,
    ): Result<TranslateResult> {
        cache[key]?.let { return Result.success(it) }
        return try {
            semaphore.withPermit {
                cache[key]?.let { return@withPermit Result.success(it) }
                val res = TranslateApi.translate(text, config)
                cache[key] = res
                Result.success(res)
            }
        } catch (e: Exception) {
            Log.d(TAG, "Translation failed for provider=${config.provider}", e)
            Result.failure(e)
        }
    }

    /** Clears all cached translations. */
    @JvmStatic
    fun clear() {
        cache.clear()
    }
}
