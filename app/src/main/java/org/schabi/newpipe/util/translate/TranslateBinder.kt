package org.schabi.newpipe.util.translate

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.MenuItem
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.schabi.newpipe.R
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.util.external_communication.ShareUtils
import java.util.function.Consumer
import java.util.function.Supplier

/**
 * Binds optional translate buttons and recycling-safe async translations across PipePipe views.
 */
object TranslateBinder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private const val ALPHA_IDLE = 0.65f
    private const val ALPHA_ACTIVE = 1.0f
    private const val ALPHA_LOADING = 0.35f

    private fun resolveActiveColor(context: Context, forceLight: Boolean): Int {
        return if (forceLight) {
            0xFF64B5F6.toInt()
        } else {
            ThemeHelper.resolveColorFromAttr(context, android.R.attr.colorAccent)
        }
    }

    private fun resolveIdleColor(context: Context, forceLight: Boolean): Int {
        return if (forceLight) {
            Color.WHITE
        } else {
            ThemeHelper.resolveColorFromAttr(context, androidx.appcompat.R.attr.colorControlNormal)
        }
    }

    @JvmStatic
    fun updateButtonTint(
        button: ImageView,
        active: Boolean,
        loading: Boolean = false,
        forceLight: Boolean = false,
    ) {
        if (active) {
            button.setImageResource(R.drawable.ic_translate_on)
            ImageViewCompat.setImageTintList(button, null)
        } else {
            button.setImageResource(R.drawable.ic_translate)
            val color = resolveIdleColor(button.context, forceLight)
            ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(color))
        }
        button.alpha = when {
            loading -> ALPHA_LOADING
            active -> ALPHA_ACTIVE
            else -> ALPHA_IDLE
        }
        button.contentDescription = button.context.getString(
            if (active) R.string.translate_show_original else R.string.translate_action
        )
    }

    @JvmStatic
    fun updateMenuItem(item: MenuItem?, context: Context, active: Boolean) {
        if (item == null) return
        val config = TranslateSettings.read(context)
        item.isVisible = config.enabled
        // Use explicit ON/OFF label + check badge icon instead of a blank checkbox square
        item.title = context.getString(
            if (active) R.string.translate_all_on else R.string.translate_all_off
        )
        val icon = ContextCompat.getDrawable(
            context,
            if (active) R.drawable.ic_translate_on else R.drawable.ic_translate
        )?.mutate() ?: return
        if (!active) {
            icon.setTint(Color.WHITE)
            icon.alpha = 210
        } else {
            icon.alpha = 255
        }
        item.icon = icon
    }

    @JvmStatic
    fun updateTitlesMenuItem(item: MenuItem?, context: Context, active: Boolean) {
        if (item == null) return
        val config = TranslateSettings.read(context)
        item.isVisible = config.enabled
        item.title = context.getString(
            if (active) R.string.translate_titles_on else R.string.translate_titles_off
        )
        val icon = ContextCompat.getDrawable(
            context,
            if (active) R.drawable.ic_translate_on else R.drawable.ic_translate
        )?.mutate() ?: return
        if (!active) {
            icon.setTint(Color.WHITE)
            icon.alpha = 210
        } else {
            icon.alpha = 255
        }
        item.icon = icon
    }

    private fun formatOutput(original: String, translated: String, mode: TranslateDisplayMode): String {
        return if (mode == TranslateDisplayMode.APPEND && translated != original) {
            "$original\n$translated"
        } else {
            translated
        }
    }

    /**
     * Checks if [displayedText] matches a cached translation of [originalText] (used by
     * VideoDetailFragment to avoid unnecessary redraws).
     */
    @JvmStatic
    fun isShowingTranslation(context: Context, originalText: String?, displayedText: String?): Boolean {
        if (originalText.isNullOrBlank() || displayedText.isNullOrBlank()) return false
        val config = TranslateSettings.read(context)
        if (!config.enabled) return false
        val cached = TranslateRepository.getCached(originalText, config)?.translatedText ?: return false
        return displayedText == cached || displayedText == formatOutput(originalText, cached, config.displayMode)
    }

    private class RowBinding(val originalText: String) {
        var job: Job? = null
        var showingTranslation: Boolean = false
        var translatedText: String? = null

        fun cancel() {
            job?.cancel()
            job = null
        }
    }

    /**
     * Binds a stream list item's title view and optional inline translate button.
     */
    @JvmStatic
    @JvmOverloads
    fun bindStreamItem(
        button: ImageView?,
        titleView: TextView,
        originalTitle: String?,
        surface: TranslateSurface = TranslateSurface.FEED,
    ) {
        (titleView.getTag(R.id.translate_binding) as? RowBinding)?.cancel()
        val text = originalTitle.orEmpty()
        val binding = RowBinding(text)
        titleView.setTag(R.id.translate_binding, binding)

        val config = TranslateSettings.read(titleView.context)
        val showButton = config.isSurfaceVisible(surface) && text.isNotBlank()
        button?.visibility = if (showButton) View.VISIBLE else View.GONE

        if (!config.enabled || text.isBlank()) {
            return
        }

        val autoActive = TranslateSession.isViewAutoTranslate(titleView, config)
        val cached = TranslateRepository.getCached(text, config)
        if (cached != null) {
            binding.translatedText = cached.translatedText
        }

        fun applyState() {
            val translated = binding.translatedText
            if (binding.showingTranslation && translated != null) {
                titleView.text = formatOutput(text, translated, config.displayMode)
                if (button != null) updateButtonTint(button, active = true)
            } else {
                titleView.text = text
                if (button != null) updateButtonTint(button, active = false)
            }
        }

        fun triggerTranslate(forceTranslate: Boolean) {
            val currentConfig = TranslateSettings.read(titleView.context)
            val already = TranslateRepository.getCached(text, currentConfig)
            if (already != null) {
                binding.translatedText = already.translatedText
                binding.showingTranslation = true
                if (titleView.getTag(R.id.translate_binding) === binding) {
                    titleView.text = formatOutput(text, already.translatedText, currentConfig.displayMode)
                    if (button != null) updateButtonTint(button, active = true)
                }
                return
            }
            if (!forceTranslate && currentConfig.skipSameScript
                && !TranslateApi.needsTranslation(text, currentConfig.targetLanguage)
            ) {
                return
            }
            binding.cancel()
            if (button != null) updateButtonTint(button, active = false, loading = true)
            binding.job = scope.launch {
                val res = TranslateRepository.translate(text, currentConfig)
                if (titleView.getTag(R.id.translate_binding) !== binding) return@launch
                res.onSuccess { result ->
                    binding.translatedText = result.translatedText
                    binding.showingTranslation = true
                    titleView.text = formatOutput(text, result.translatedText, currentConfig.displayMode)
                    if (button != null) updateButtonTint(button, active = true, loading = false)
                }.onFailure {
                    if (button != null) updateButtonTint(button, active = false, loading = false)
                    if (forceTranslate) {
                        Toast.makeText(
                            titleView.context,
                            R.string.translate_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        if (autoActive && (!config.skipSameScript || TranslateApi.needsTranslation(text, config.targetLanguage))) {
            if (cached != null) {
                binding.showingTranslation = true
                applyState()
            } else {
                if (button != null) updateButtonTint(button, active = false)
                triggerTranslate(forceTranslate = false)
            }
        } else {
            if (button != null) updateButtonTint(button, active = false)
        }

        button?.setOnClickListener {
            if (binding.showingTranslation) {
                binding.showingTranslation = false
                applyState()
            } else {
                triggerTranslate(forceTranslate = true)
            }
        }
        button?.setOnLongClickListener {
            TranslateSettings.showLanguagePicker(button.context) {
                binding.translatedText = null
                triggerTranslate(forceTranslate = true)
            }
            true
        }
    }

    /**
     * Binds a comment or reply row with an inline translate button and optional bulk translation.
     */
    @JvmStatic
    fun bindCommentItem(
        button: ImageView?,
        contentView: TextView,
        originalContent: CharSequence,
        plainText: String,
        onTextApplied: Consumer<Boolean>,
    ) {
        (contentView.getTag(R.id.translate_binding) as? RowBinding)?.cancel()
        val binding = RowBinding(plainText)
        contentView.setTag(R.id.translate_binding, binding)

        val config = TranslateSettings.read(contentView.context)
        val showButton = config.isSurfaceVisible(TranslateSurface.COMMENTS) && plainText.isNotBlank()
        button?.visibility = if (showButton) View.VISIBLE else View.GONE

        if (!config.enabled || plainText.isBlank()) {
            return
        }

        fun showTranslated(translated: String, cfg: TranslateConfig) {
            if (cfg.displayMode == TranslateDisplayMode.APPEND && translated != plainText) {
                val ssb = SpannableStringBuilder(originalContent)
                ssb.append("\n")
                val start = ssb.length
                val divider = cfg.targetLanguage.uppercase() + ": "
                ssb.append(divider)
                ssb.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start,
                    ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                val accent = ThemeHelper.resolveColorFromAttr(
                    contentView.context,
                    android.R.attr.colorAccent
                )
                ssb.setSpan(
                    ForegroundColorSpan(accent),
                    start,
                    ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                ssb.append(translated)
                contentView.setText(ssb, TextView.BufferType.SPANNABLE)
            } else {
                contentView.setText(translated, TextView.BufferType.SPANNABLE)
            }
            onTextApplied.accept(true)
            if (button != null) updateButtonTint(button, active = true)
        }

        fun showOriginal() {
            contentView.setText(originalContent, TextView.BufferType.SPANNABLE)
            onTextApplied.accept(false)
            if (button != null) updateButtonTint(button, active = false)
        }

        fun triggerTranslate(forceTranslate: Boolean) {
            val currentConfig = TranslateSettings.read(contentView.context)
            val already = TranslateRepository.getCached(plainText, currentConfig)
            if (already != null) {
                binding.translatedText = already.translatedText
                binding.showingTranslation = true
                if (contentView.getTag(R.id.translate_binding) === binding) {
                    showTranslated(already.translatedText, currentConfig)
                }
                return
            }
            if (!forceTranslate && currentConfig.skipSameScript
                && !TranslateApi.needsTranslation(plainText, currentConfig.targetLanguage)
            ) {
                return
            }
            binding.cancel()
            if (button != null) updateButtonTint(button, active = false, loading = true)
            binding.job = scope.launch {
                val res = TranslateRepository.translate(plainText, currentConfig)
                if (contentView.getTag(R.id.translate_binding) !== binding) return@launch
                res.onSuccess { result ->
                    binding.translatedText = result.translatedText
                    binding.showingTranslation = true
                    showTranslated(result.translatedText, currentConfig)
                }.onFailure {
                    if (button != null) updateButtonTint(button, active = false, loading = false)
                    if (forceTranslate) {
                        Toast.makeText(
                            contentView.context,
                            R.string.translate_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        val autoActive = TranslateSession.isViewAutoTranslate(contentView, config)
        if (autoActive && (!config.skipSameScript || TranslateApi.needsTranslation(plainText, config.targetLanguage))) {
            val cached = TranslateRepository.getCached(plainText, config)
            if (cached != null) {
                binding.translatedText = cached.translatedText
                binding.showingTranslation = true
                showTranslated(cached.translatedText, config)
            } else {
                if (button != null) updateButtonTint(button, active = false)
                triggerTranslate(forceTranslate = false)
            }
        } else {
            if (button != null) updateButtonTint(button, active = false)
        }

        button?.setOnClickListener {
            if (binding.showingTranslation) {
                binding.showingTranslation = false
                showOriginal()
            } else {
                triggerTranslate(forceTranslate = true)
            }
        }
        button?.setOnLongClickListener {
            TranslateSettings.showLanguagePicker(button.context) {
                binding.translatedText = null
                triggerTranslate(forceTranslate = true)
            }
            true
        }
    }

    /**
     * Binds a regular live/VOD chat message. Supports both automatic bulk translation and
     * tap-to-translate on individual messages.
     */
    @JvmStatic
    fun bindChatMessage(
        textView: TextView,
        authorName: String,
        originalText: String,
        forceLight: Boolean,
        autoTranslate: Boolean,
    ) {
        (textView.getTag(R.id.translate_chat_binding) as? RowBinding)?.cancel()
        val binding = RowBinding(originalText)
        textView.setTag(R.id.translate_chat_binding, binding)

        val config = TranslateSettings.read(textView.context)
        val nameColor = if (forceLight) 0xFFBBBBBB.toInt() else 0xFF888888.toInt()
        val translatedColor = if (forceLight) 0xFF90CAF9.toInt() else ThemeHelper.resolveColorFromAttr(
            textView.context, android.R.attr.colorAccent
        )

        fun render(displayText: String, isTranslated: Boolean) {
            val ssb = SpannableStringBuilder(authorName)
            ssb.setSpan(StyleSpan(Typeface.BOLD), 0, authorName.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.setSpan(ForegroundColorSpan(nameColor), 0, authorName.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ssb.append("  ")
            val msgStart = ssb.length
            ssb.append(displayText)
            if (isTranslated && config.displayMode == TranslateDisplayMode.APPEND) {
                val origLen = originalText.length
                if (msgStart + origLen + 1 < ssb.length) {
                    ssb.setSpan(
                        ForegroundColorSpan(translatedColor),
                        msgStart + origLen + 1,
                        ssb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                }
            } else if (isTranslated) {
                ssb.setSpan(
                    ForegroundColorSpan(translatedColor),
                    msgStart,
                    ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (forceLight) textView.setTextColor(Color.WHITE)
            textView.text = ssb
        }

        render(originalText, isTranslated = false)

        if (!config.enabled || originalText.isBlank()) {
            textView.setOnClickListener(null)
            return
        }

        fun fetchAndRender(forceTranslate: Boolean) {
            val currentConfig = TranslateSettings.read(textView.context)
            val cached = TranslateRepository.getCached(originalText, currentConfig)
            if (cached != null) {
                binding.translatedText = cached.translatedText
                binding.showingTranslation = true
                if (textView.getTag(R.id.translate_chat_binding) === binding) {
                    val out = formatOutput(originalText, cached.translatedText, currentConfig.displayMode)
                    render(out, isTranslated = cached.translatedText != originalText)
                }
                return
            }
            if (!forceTranslate && currentConfig.skipSameScript
                && !TranslateApi.needsTranslation(originalText, currentConfig.targetLanguage)
            ) {
                return
            }
            binding.cancel()
            binding.job = scope.launch {
                val res = TranslateRepository.translate(originalText, currentConfig)
                if (textView.getTag(R.id.translate_chat_binding) !== binding) return@launch
                res.onSuccess { result ->
                    binding.translatedText = result.translatedText
                    binding.showingTranslation = true
                    val out = formatOutput(originalText, result.translatedText, currentConfig.displayMode)
                    render(out, isTranslated = result.translatedText != originalText)
                }.onFailure {
                    if (forceTranslate) {
                        Toast.makeText(
                            textView.context,
                            R.string.translate_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        if (autoTranslate && (!config.skipSameScript || TranslateApi.needsTranslation(originalText, config.targetLanguage))) {
            fetchAndRender(forceTranslate = false)
        }

        textView.setOnClickListener {
            if (binding.showingTranslation) {
                binding.showingTranslation = false
                render(originalText, isTranslated = false)
            } else {
                fetchAndRender(forceTranslate = true)
            }
        }
    }

    /**
     * Binds a Super Chat message body for translation.
     */
    @JvmStatic
    fun bindChatSuperChatText(
        textView: TextView,
        originalText: String,
        bodyColor: Int,
        autoTranslate: Boolean,
    ) {
        (textView.getTag(R.id.translate_chat_binding) as? RowBinding)?.cancel()
        val binding = RowBinding(originalText)
        textView.setTag(R.id.translate_chat_binding, binding)

        val fg = if (ColorUtils.calculateLuminance(bodyColor) > 0.5) Color.BLACK else Color.WHITE
        textView.setTextColor(fg)
        textView.text = originalText

        val config = TranslateSettings.read(textView.context)
        if (!config.enabled || originalText.isBlank()) {
            textView.setOnClickListener(null)
            return
        }

        fun fetchAndRender(forceTranslate: Boolean) {
            val currentConfig = TranslateSettings.read(textView.context)
            val cached = TranslateRepository.getCached(originalText, currentConfig)
            if (cached != null) {
                binding.translatedText = cached.translatedText
                binding.showingTranslation = true
                if (textView.getTag(R.id.translate_chat_binding) === binding) {
                    textView.text = formatOutput(originalText, cached.translatedText, currentConfig.displayMode)
                }
                return
            }
            if (!forceTranslate && currentConfig.skipSameScript
                && !TranslateApi.needsTranslation(originalText, currentConfig.targetLanguage)
            ) {
                return
            }
            binding.cancel()
            binding.job = scope.launch {
                val res = TranslateRepository.translate(originalText, currentConfig)
                if (textView.getTag(R.id.translate_chat_binding) !== binding) return@launch
                res.onSuccess { result ->
                    binding.translatedText = result.translatedText
                    binding.showingTranslation = true
                    textView.text = formatOutput(originalText, result.translatedText, currentConfig.displayMode)
                }.onFailure {
                    if (forceTranslate) {
                        Toast.makeText(
                            textView.context,
                            R.string.translate_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        if (autoTranslate && (!config.skipSameScript || TranslateApi.needsTranslation(originalText, config.targetLanguage))) {
            fetchAndRender(forceTranslate = false)
        }

        textView.setOnClickListener {
            if (binding.showingTranslation) {
                binding.showingTranslation = false
                textView.text = originalText
            } else {
                fetchAndRender(forceTranslate = true)
            }
        }
    }

    /**
     * Controller for single-target translate buttons (video title, video description,
     * channel bio, channel name, playlist title).
     */
    class SingleTargetController(
        private val button: ImageView,
        private val surface: TranslateSurface,
        private val originalTextSupplier: Supplier<String?>,
        private val applyTranslated: Consumer<String>,
        private val restoreOriginal: Runnable,
    ) {
        private var job: Job? = null
        private var showingTranslation = false
        private var lastOriginal: String? = null
        private var lastTranslated: String? = null

        init {
            refreshVisibility()
            button.setOnClickListener { toggle() }
            button.setOnLongClickListener {
                TranslateSettings.showLanguagePicker(button.context) {
                    lastTranslated = null
                    translateNow()
                }
                true
            }
        }

        fun refreshVisibility() {
            val config = TranslateSettings.read(button.context)
            val text = originalTextSupplier.get()
            button.visibility = if (config.isSurfaceVisible(surface) && !text.isNullOrBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
            updateButtonTint(button, active = showingTranslation, loading = job?.isActive == true)
        }

        fun reset() {
            job?.cancel()
            job = null
            showingTranslation = false
            lastOriginal = null
            lastTranslated = null
            refreshVisibility()
        }

        fun isShowingTranslation(displayed: String?): Boolean {
            if (!showingTranslation || displayed == null) return false
            val translated = lastTranslated ?: return false
            val orig = lastOriginal ?: ""
            val config = TranslateSettings.read(button.context)
            return displayed == translated || displayed == formatOutput(orig, translated, config.displayMode)
        }

        fun setAutoTranslate(active: Boolean) {
            val text = originalTextSupplier.get()
            if (text.isNullOrBlank()) return
            val config = TranslateSettings.read(button.context)
            if (!config.enabled) return
            if (active) {
                if (showingTranslation && lastOriginal == text) {
                    return
                }
                if (config.skipSameScript
                    && !TranslateApi.needsTranslation(text, config.targetLanguage)
                ) {
                    return
                }
                translateInternal(forceTranslate = false)
            } else if (showingTranslation) {
                showingTranslation = false
                job?.cancel()
                job = null
                restoreOriginal.run()
                updateButtonTint(button, active = false)
            }
        }

        fun toggle() {
            if (showingTranslation) {
                showingTranslation = false
                restoreOriginal.run()
                updateButtonTint(button, active = false)
            } else {
                translateNow()
            }
        }

        private fun translateNow() {
            translateInternal(forceTranslate = true)
        }

        private fun translateInternal(forceTranslate: Boolean) {
            val text = originalTextSupplier.get()
            if (text.isNullOrBlank()) return
            val config = TranslateSettings.read(button.context)
            if (!config.enabled) return

            lastOriginal = text
            val cached = TranslateRepository.getCached(text, config)
            if (cached != null) {
                lastTranslated = cached.translatedText
                showingTranslation = true
                applyTranslated.accept(formatOutput(text, cached.translatedText, config.displayMode))
                updateButtonTint(button, active = true)
                return
            }

            job?.cancel()
            updateButtonTint(button, active = false, loading = true)
            job = scope.launch {
                val res = TranslateRepository.translate(text, config)
                job = null
                res.onSuccess { result ->
                    if (originalTextSupplier.get() != text) return@launch
                    lastTranslated = result.translatedText
                    showingTranslation = true
                    applyTranslated.accept(formatOutput(text, result.translatedText, config.displayMode))
                    updateButtonTint(button, active = true, loading = false)
                }.onFailure {
                    updateButtonTint(button, active = false, loading = false)
                    if (forceTranslate) {
                        Toast.makeText(
                            button.context,
                            R.string.translate_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    /**
     * Shows a quick dialog with the translated title for a stream (used from long-press menus).
     */
    @JvmStatic
    fun translateAndShowDialog(fragment: Fragment, title: String?) {
        val context = fragment.context ?: return
        if (title.isNullOrBlank()) return
        val config = TranslateSettings.read(context)
        val langName = TranslateSettings.getLanguageDisplayName(context, config.targetLanguage)

        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.translate_dialog_title, langName))
            .setMessage(context.getString(R.string.translate_loading))
            .setNegativeButton(android.R.string.cancel, null)
            .show()

        scope.launch {
            val res = TranslateRepository.translate(title, config)
            if (!fragment.isAdded || !dialog.isShowing) return@launch
            res.onSuccess { result ->
                val message = "${result.translatedText}\n\n—\n$title"
                dialog.setMessage(message)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                    visibility = View.VISIBLE
                }
                // Replace with action-enabled dialog when ready
                dialog.dismiss()
                AlertDialog.Builder(context)
                    .setTitle(context.getString(R.string.translate_dialog_title, langName))
                    .setMessage(message)
                    .setPositiveButton(android.R.string.copy) { _, _ ->
                        ShareUtils.copyToClipboard(context, result.translatedText)
                    }
                    .setNeutralButton(R.string.translate_change_language) { _, _ ->
                        TranslateSettings.showLanguagePicker(context) {
                            translateAndShowDialog(fragment, title)
                        }
                    }
                    .setNegativeButton(android.R.string.ok, null)
                    .show()
            }.onFailure {
                dialog.setMessage(context.getString(R.string.translate_failed_toast))
            }
        }
    }
}
