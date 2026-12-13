package org.schabi.newpipe.error

import android.content.Context
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R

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
}
