package org.schabi.newpipe.error

import android.content.Context
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.exceptions.ParsingException

enum class ErrorImpact { SILENT, WARNING, ERROR, BLOCKING }

object ErrorDisplayPolicy {
    @JvmStatic
    fun shouldDisplay(context: Context?, impact: ErrorImpact): Boolean = when (impact) {
        ErrorImpact.SILENT -> false
        ErrorImpact.WARNING -> context != null && PreferenceManager
            .getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.show_error_warnings_key), false)
        ErrorImpact.ERROR, ErrorImpact.BLOCKING -> true
    }

    fun extractionImpact(errors: List<Throwable>, hasContent: Boolean): ErrorImpact {
        if (!hasContent || errors.isEmpty()) return ErrorImpact.ERROR
        val warningsOnly = errors.all {
            it is ParsingException && it.cause == null && AntiBotHints.find(it) == null
        }
        return if (warningsOnly) ErrorImpact.WARNING else ErrorImpact.ERROR
    }
}
