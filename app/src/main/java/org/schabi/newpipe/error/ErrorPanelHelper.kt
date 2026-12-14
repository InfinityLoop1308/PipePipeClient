package org.schabi.newpipe.error

import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.ktx.animate

class ErrorPanelHelper(rootView: View, private val listener: ActionListener) {
    fun interface ActionListener {
        fun onAction(action: ErrorAction)
    }

    private val panel: View = rootView.findViewById(R.id.error_panel)
    private val message: TextView = panel.findViewById(R.id.error_message_view)
    private val serviceInfo: TextView = panel.findViewById(R.id.error_message_service_info_view)
    private val explanation: TextView = panel.findViewById(R.id.error_message_service_explanation_view)
    private val buttons = listOf<Button>(
        panel.findViewById(R.id.error_action_button),
        panel.findViewById(R.id.error_retry_button),
        panel.findViewById(R.id.error_report_button)
    )
    private val retry = Runnable { listener.onAction(ErrorAction.Retry) }
    private var automaticRetryUsed = false
    private var dispatchingAutomaticRetry = false
    private val automaticRetry = Runnable {
        dispatchingAutomaticRetry = true
        try {
            retry.run()
        } finally {
            dispatchingAutomaticRetry = false
        }
    }

    fun scheduleAutomaticRetry(error: ErrorPresentation): Boolean {
        if (error.retryPolicy != RetryPolicy.AUTOMATIC || automaticRetryUsed) return false
        automaticRetryUsed = panel.postDelayed(automaticRetry, 1_000)
        return automaticRetryUsed
    }

    // On TV the list under the panel otherwise traps D-pad focus inside its bounds.
    private val itemsList: View? = rootView.findViewById(R.id.items_list)
    private val listWasFocusable = itemsList?.isFocusable ?: false

    fun show(error: ErrorPresentation, requestFocus: Boolean) {
        val context = panel.context
        message.text = error.getMessage(context)
        serviceInfo.isVisible = error.explanation != null && error.serviceName != null
        if (serviceInfo.isVisible) {
            serviceInfo.text = context.getString(R.string.service_provides_reason, error.serviceName)
        }
        explanation.text = error.explanation
        explanation.isVisible = error.explanation != null
        val reportAll = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.report_all_panel_errors_key), false)
        val actions = if (reportAll && !error.reportable) error.actions + ErrorAction.Report else error.actions
        showActions(actions, requestFocus)
    }

    fun showTextError(text: String) {
        message.text = text
        serviceInfo.isVisible = false
        explanation.isVisible = false
        showActions(emptyList(), false)
    }

    private fun showActions(actions: List<ErrorAction>, requestFocus: Boolean) {
        panel.removeCallbacks(automaticRetry)
        panel.removeCallbacks(retry)
        buttons.forEachIndexed { index, button ->
            val action = actions.getOrNull(index)
            button.isVisible = action != null
            if (action == null) {
                button.setOnClickListener(null)
            } else {
                button.setText(action.label)
                button.setOnClickListener {
                    if (action == ErrorAction.Retry) {
                        automaticRetryUsed = false
                        panel.removeCallbacks(retry)
                        panel.postDelayed(retry, 300)
                    } else {
                        listener.onAction(action)
                    }
                }
            }
        }
        itemsList?.isFocusable = actions.isEmpty() && listWasFocusable
        panel.animate(true, 300)
        // An offscreen tab must not steal focus from the current fragment.
        if (requestFocus && actions.isNotEmpty()) buttons.first().requestFocus()
    }

    fun hide() {
        // Starting the automatic retry also hides the panel, but isn't a new request.
        if (!dispatchingAutomaticRetry) automaticRetryUsed = false
        dispose()
        panel.animate(false, 150)
    }

    fun isVisible(): Boolean = panel.isVisible

    fun dispose() {
        panel.removeCallbacks(automaticRetry)
        panel.removeCallbacks(retry)
        buttons.forEach { it.setOnClickListener(null) }
        itemsList?.isFocusable = listWasFocusable
    }
}
