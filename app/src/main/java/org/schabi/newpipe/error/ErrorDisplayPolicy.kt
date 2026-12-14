package org.schabi.newpipe.error

import android.content.Context
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R

enum class ErrorImpact { SILENT, WARNING, ERROR }

object ErrorDisplayPolicy {
    fun shouldShowSnackbar(context: Context?, impact: ErrorImpact): Boolean =
        impact == ErrorImpact.ERROR || context != null && PreferenceManager
            .getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.show_error_warnings_key), false)

    @JvmStatic
    fun shouldDisplay(context: Context?, impact: ErrorImpact): Boolean =
        impact != ErrorImpact.SILENT && shouldShowSnackbar(context, impact)
}
