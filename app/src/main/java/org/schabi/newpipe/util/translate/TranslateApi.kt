package org.schabi.newpipe.util.translate

import android.util.Log
import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.DownloaderImpl
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class TranslateResult(
    val translatedText: String,
    val detectedSourceLang: String? = null,
)

/**
 * Free HTTP translation client supporting:
 * 1. Google Translate web endpoint (gtx) with automatic fallback to dict-chrome-ex
 * 2. Lingva Translate (open-source privacy frontend, configurable instance)
 * 3. LibreTranslate (self-hosted / custom instance, optional API key)
 *
 * Reuses PipePipe's [DownloaderImpl] OkHttpClient so proxy and TLS settings are honored.
 */
object TranslateApi {
    private const val TAG = "TranslateApi"
    private const val MAX_CHUNK_LENGTH = 4000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
    private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()

    private val LATIN_TARGET_LANGS = setOf(
        "en", "es", "fr", "de", "it", "pt", "nl", "pl", "ro", "sv", "no", "da", "fi",
        "cs", "sk", "hu", "tr", "id", "ms", "vi", "tl", "ca", "hr", "sl", "et", "lv", "lt"
    )

    private val httpClient by lazy {
        DownloaderImpl.getInstance().client.newBuilder()
            .callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Heuristic used by automatic batch translation (feeds & live chat) to skip strings that are
     * already clearly written in the same script as the target language.
     * Explicit user taps always translate regardless of this check.
     */
    @JvmStatic
    fun needsTranslation(text: String, targetLang: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val baseLang = targetLang.lowercase().substringBefore('-')

        var letterCount = 0
        var nonLatinCount = 0
        var cjkCount = 0
        var hangulCount = 0
        var cyrillicCount = 0
        var arabicCount = 0

        for (ch in trimmed) {
            if (!ch.isLetter()) continue
            letterCount++
            val block = Character.UnicodeBlock.of(ch)
            when (block) {
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS,
                Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
                Character.UnicodeBlock.HIRAGANA,
                Character.UnicodeBlock.KATAKANA,
                Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS -> {
                    cjkCount++
                    nonLatinCount++
                }
                Character.UnicodeBlock.HANGUL_SYLLABLES,
                Character.UnicodeBlock.HANGUL_JAMO -> {
                    hangulCount++
                    nonLatinCount++
                }
                Character.UnicodeBlock.CYRILLIC,
                Character.UnicodeBlock.CYRILLIC_SUPPLEMENTARY -> {
                    cyrillicCount++
                    nonLatinCount++
                }
                Character.UnicodeBlock.ARABIC,
                Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A,
                Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B -> {
                    arabicCount++
                    nonLatinCount++
                }
                Character.UnicodeBlock.BASIC_LATIN,
                Character.UnicodeBlock.LATIN_1_SUPPLEMENT,
                Character.UnicodeBlock.LATIN_EXTENDED_A,
                Character.UnicodeBlock.LATIN_EXTENDED_B -> {
                    // Latin letter
                }
                else -> nonLatinCount++
            }
        }

        if (letterCount == 0) return false
        if (baseLang in LATIN_TARGET_LANGS) {
            return nonLatinCount > 0
        }
        return when (baseLang) {
            "zh", "ja" -> cjkCount * 2 < letterCount
            "ko" -> hangulCount * 2 < letterCount
            "ru", "uk", "bg" -> cyrillicCount * 2 < letterCount
            "ar", "fa", "ur" -> arabicCount * 2 < letterCount
            else -> true
        }
    }

    /**
     * Translates [text] synchronously on a background thread.
     * Throws [IOException] on network/HTTP/parse errors.
     */
    fun translate(text: String, config: TranslateConfig): TranslateResult {
        if (text.isBlank()) return TranslateResult(text)
        val chunks = splitIntoChunks(text, MAX_CHUNK_LENGTH)
        if (chunks.size == 1) {
            return translateChunk(chunks[0], config)
        }
        val sb = StringBuilder()
        var detected: String? = null
        for ((index, chunk) in chunks.withIndex()) {
            val part = translateChunk(chunk, config)
            if (index > 0 && !sb.endsWith("\n") && !part.translatedText.startsWith("\n")) {
                sb.append('\n')
            }
            sb.append(part.translatedText)
            if (detected == null) detected = part.detectedSourceLang
        }
        return TranslateResult(sb.toString(), detected)
    }

    /**
     * Translates up to ~25 short strings in a single HTTP POST request via Google's
     * dict-chrome-ex endpoint (repeated `q=` form params). Returns null if the response count
     * does not match [texts], allowing the caller to safely fall back to single-item requests.
     */
    fun translateBatch(texts: List<String>, config: TranslateConfig): List<TranslateResult>? {
        if (texts.isEmpty()) return emptyList()
        if (config.provider != TranslateProvider.GOOGLE) return null
        val tl = urlEncode(config.targetLanguage)
        val url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=$tl"
        val formBody = buildString {
            texts.forEachIndexed { index, text ->
                if (index > 0) append('&')
                append("q=")
                append(urlEncode(text))
            }
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(formBody.toRequestBody(FORM_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Batch translate HTTP ${response.code}")
            }
            val raw = response.body?.string() ?: throw IOException("Empty batch response")
            val root = JsonParser.array().from(raw)
            if (root.size != texts.size) {
                Log.d(TAG, "Batch size mismatch: expected ${texts.size}, got ${root.size}")
                return null
            }
            val out = ArrayList<TranslateResult>(root.size)
            for (entry in root) {
                when (entry) {
                    is JsonArray -> out.add(
                        TranslateResult(
                            translatedText = entry.getString(0).orEmpty(),
                            detectedSourceLang = if (entry.size > 1) entry.getString(1) else null,
                        )
                    )
                    is String -> out.add(TranslateResult(translatedText = entry))
                    else -> return null
                }
            }
            return out
        }
    }

    private fun translateChunk(chunk: String, config: TranslateConfig): TranslateResult {
        return when (config.provider) {
            TranslateProvider.GOOGLE -> translateGoogleWithFallback(chunk, config.targetLanguage)
            TranslateProvider.LINGVA -> translateLingva(chunk, config)
            TranslateProvider.LIBRE -> translateLibre(chunk, config)
        }
    }

    private fun translateGoogleWithFallback(text: String, targetLang: String): TranslateResult {
        val primaryError = try {
            return translateGoogleGtx(text, targetLang)
        } catch (e: Exception) {
            Log.d(TAG, "Google gtx endpoint failed, trying fallback", e)
            e
        }
        return try {
            translateGoogleChromeEx(text, targetLang)
        } catch (fallbackError: Exception) {
            Log.w(TAG, "Google fallback endpoint also failed", fallbackError)
            throw (primaryError as? IOException) ?: IOException(primaryError.message, primaryError)
        }
    }

    private fun translateGoogleGtx(text: String, targetLang: String): TranslateResult {
        val tl = urlEncode(targetLang)
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$tl&dt=t"
        val body = "q=${urlEncode(text)}".toRequestBody(FORM_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Translate HTTP ${response.code}")
            }
            val raw = response.body?.string() ?: throw IOException("Empty translation response")
            return parseGoogleGtx(raw)
        }
    }

    private fun parseGoogleGtx(raw: String): TranslateResult {
        val root = JsonParser.array().from(raw)
        val segments = root.getArray(0) ?: throw IOException("Unexpected gtx JSON format")
        val sb = StringBuilder()
        for (item in segments) {
            if (item is JsonArray && item.size > 0) {
                val part = item.getString(0)
                if (part != null) sb.append(part)
            }
        }
        val detected = if (root.size > 2) root.getString(2) else null
        return TranslateResult(sb.toString(), detected)
    }

    private fun translateGoogleChromeEx(text: String, targetLang: String): TranslateResult {
        val tl = urlEncode(targetLang)
        val url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=$tl"
        val body = "q=${urlEncode(text)}".toRequestBody(FORM_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Translate fallback HTTP ${response.code}")
            }
            val raw = response.body?.string() ?: throw IOException("Empty fallback response")
            return parseGoogleChromeEx(raw)
        }
    }

    private fun parseGoogleChromeEx(raw: String): TranslateResult {
        val root = JsonParser.array().from(raw)
        if (root.isEmpty()) throw IOException("Empty fallback array")
        val first = root[0]
        return when (first) {
            is JsonArray -> TranslateResult(
                translatedText = first.getString(0).orEmpty(),
                detectedSourceLang = if (first.size > 1) first.getString(1) else null
            )
            is String -> TranslateResult(translatedText = first)
            else -> throw IOException("Unexpected fallback JSON format")
        }
    }

    private fun translateLingva(text: String, config: TranslateConfig): TranslateResult {
        val baseUrl = config.resolvedInstanceUrl()
        val encodedText = urlEncode(text).replace("+", "%20")
        val url = "$baseUrl/api/v1/auto/${urlEncode(config.targetLanguage)}/$encodedText"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Lingva HTTP ${response.code}")
            }
            val raw = response.body?.string() ?: throw IOException("Empty Lingva response")
            val obj: JsonObject = JsonParser.`object`().from(raw)
            val translated = obj.getString("translation")
                ?: throw IOException("Missing translation field in Lingva response")
            val detected = obj.getObject("info")?.getString("detectedSource")
            return TranslateResult(translated, detected)
        }
    }

    private fun translateLibre(text: String, config: TranslateConfig): TranslateResult {
        val baseUrl = config.resolvedInstanceUrl()
        val jsonWriter = JsonWriter.string()
            .`object`()
            .value("q", text)
            .value("source", "auto")
            .value("target", config.targetLanguage)
            .value("format", "text")
        if (config.apiKey.isNotBlank()) {
            jsonWriter.value("api_key", config.apiKey.trim())
        }
        val payload = jsonWriter.end().done()
        val request = Request.Builder()
            .url("$baseUrl/translate")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("LibreTranslate HTTP ${response.code}")
            }
            val raw = response.body?.string() ?: throw IOException("Empty LibreTranslate response")
            val obj = JsonParser.`object`().from(raw)
            val translated = obj.getString("translatedText")
                ?: throw IOException("Missing translatedText in LibreTranslate response")
            val detected = obj.getObject("detectedLanguage")?.getString("language")
            return TranslateResult(translated, detected)
        }
    }

    private fun splitIntoChunks(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val result = ArrayList<String>()
        val current = StringBuilder()
        for (line in text.split('\n')) {
            if (line.length > maxLen) {
                if (current.isNotEmpty()) {
                    result.add(current.toString())
                    current.clear()
                }
                var start = 0
                while (start < line.length) {
                    val end = (start + maxLen).coerceAtMost(line.length)
                    result.add(line.substring(start, end))
                    start = end
                }
            } else if (current.length + line.length + 1 > maxLen) {
                result.add(current.toString())
                current.clear()
                current.append(line)
            } else {
                if (current.isNotEmpty()) current.append('\n')
                current.append(line)
            }
        }
        if (current.isNotEmpty()) {
            result.add(current.toString())
        }
        return result
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
