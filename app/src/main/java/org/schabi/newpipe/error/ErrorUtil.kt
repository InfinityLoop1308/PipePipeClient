package org.schabi.newpipe.error

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import org.schabi.newpipe.R

/**
 * This class contains all of the methods that should be used to let the user know that an error has
 * occurred in the least intrusive way possible for each case. This class is for unexpected errors,
 * for handled errors (e.g. network errors) use e.g. [ErrorPanelHelper] instead.
 * - Use a snackbar if the exception is not critical and it happens in a place where a root view
 *      is available.
 * - Use a notification if the exception happens inside a background service (player, subscription
 *      import, ...) or there is no activity/fragment from which to extract a root view.
 * - Finally use the error activity only as a last resort in case the exception is critical and
 *      happens in an open activity (since the workflow would be interrupted anyway in that case).
 */
class ErrorUtil {
    companion object {
        private const val ERROR_REPORT_NOTIFICATION_ID = 5340681

        /**
         * Starts a new error activity allowing the user to report the provided error. Only use this
         * method directly as a last resort in case the exception is critical and happens in an open
         * activity (since the workflow would be interrupted anyway in that case). So never use this
         * for background services.
         *
         * @param context the context to use to start the new activity
         * @param errorInfo the error info to be reported
         */
        @JvmStatic
        fun openActivity(context: Context, errorInfo: ErrorInfo) {
            context.startActivity(getErrorActivityIntent(context, errorInfo))
        }

        /**
         * Show a snackbar with a recovery or report action when available.
         * Use this method if the exception is not critical and it happens in a place where a root
         * view is available.
         *
         * @param context will be used to obtain the root view if it is an [Activity]; if no root
         *                view can be found an error notification is shown instead
         * @param errorInfo the error info to be reported
         */
        @JvmStatic
        fun showSnackbar(context: Context, errorInfo: ErrorInfo) {
            val rootView = if (context is Activity) context.findViewById<View>(android.R.id.content) else null
            showSnackbar(context, rootView, errorInfo)
        }

        /**
         * Show a snackbar with a recovery or report action when available.
         * Use this method if the exception is not critical and it happens in a place where a root
         * view is available.
         *
         * @param fragment will be used to obtain the root view if it has a connected [Activity]; if
         *                 no root view can be found an error notification is shown instead
         * @param errorInfo the error info to be reported
         */
        @JvmStatic
        fun showSnackbar(fragment: Fragment, errorInfo: ErrorInfo) {
            var rootView = fragment.view
            if (rootView == null && fragment.activity != null) {
                rootView = fragment.requireActivity().findViewById(android.R.id.content)
            }
            showSnackbar(fragment.requireContext(), rootView, errorInfo)
        }

        /**
         * Shortcut to calling [showSnackbar] with an [ErrorInfo] of type [UserAction.UI_ERROR]
         */
        @JvmStatic
        fun showUiErrorSnackbar(context: Context, request: String, throwable: Throwable) {
            showSnackbar(context, ErrorInfo(throwable, UserAction.UI_ERROR, request))
        }

        /**
         * Shortcut to calling [showSnackbar] with an [ErrorInfo] of type [UserAction.UI_ERROR]
         */
        @JvmStatic
        fun showUiErrorSnackbar(fragment: Fragment, request: String, throwable: Throwable) {
            showSnackbar(fragment, ErrorInfo(throwable, UserAction.UI_ERROR, request))
        }

        /** Dialogs can offer both recovery and reporting, but cannot replay the failed request. */
        @JvmStatic
        fun showDialog(activity: Activity, errorInfo: ErrorInfo) {
            if (!ErrorDisplayPolicy.shouldDisplay(activity, errorInfo.impact)) return
            if (activity.isFinishing || activity.isDestroyed) {
                createNotification(activity.applicationContext, errorInfo)
                return
            }
            val error = errorInfo.presentation
            val dialog = AlertDialog.Builder(activity)
                .setTitle(error.titleId ?: R.string.general_error)
                .setMessage(error.getMessage(activity))
                .setNegativeButton(R.string.ok, null)
            error.recovery?.let { action ->
                dialog.setPositiveButton(action.label) { _, _ -> activity.startActivity(action.intent(activity)) }
            }
            if (error.reportable) {
                dialog.setNeutralButton(ErrorAction.Report.label) { _, _ -> openActivity(activity, errorInfo) }
            }
            try {
                dialog.show()
            } catch (_: WindowManager.BadTokenException) {
                createNotification(activity.applicationContext, errorInfo)
            }
        }

        /**
         * Create an error notification with the same action as the snackbar. Use
         * this method if the exception happens inside a background service (player, subscription
         * import, ...) or there is no activity/fragment from which to extract a root view.
         *
         * @param context the context to use to show the notification
         * @param errorInfo the error info to be reported; the error message
         *                  [ErrorInfo.getMessage] will be shown in the notification
         *                  description
         */
        @JvmStatic
        fun createNotification(context: Context, errorInfo: ErrorInfo) {
            if (!ErrorDisplayPolicy.shouldDisplay(context, errorInfo.impact)) return
            val notificationBuilder = NotificationCompat.Builder(
                context, context.getString(R.string.error_report_channel_id)
            ).setContentText(errorInfo.getMessage(context))

            val action = errorInfo.singleAction(context)
            if (action?.first == ErrorAction.Report) {
                notificationBuilder
                    .setSmallIcon(R.drawable.ic_bug_report)
                    .setContentTitle(context.getString(R.string.error_report_notification_title_new))
            } else {
                notificationBuilder
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(context.getString(action?.first?.label ?: R.string.app_name))
            }

            if (action != null) {
                var pendingIntentFlags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    pendingIntentFlags = pendingIntentFlags or PendingIntent.FLAG_IMMUTABLE
                }
                val intent = action.second.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                notificationBuilder
                    .setAutoCancel(true)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            context, ERROR_REPORT_NOTIFICATION_ID, intent, pendingIntentFlags
                        )
                    )
            }

            NotificationManagerCompat.from(context)
                .notify(ERROR_REPORT_NOTIFICATION_ID, notificationBuilder.build())

            // since the notification is silent, also show a toast, otherwise the user is confused
            Toast.makeText(context, R.string.error_report_notification_toast, Toast.LENGTH_SHORT)
                .show()
        }

        private fun getErrorActivityIntent(context: Context, errorInfo: ErrorInfo): Intent {
            val intent = Intent(context, ErrorActivity::class.java)
            intent.putExtra(ErrorActivity.ERROR_INFO, errorInfo)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return intent
        }

        // Snackbars and notifications have one action and no callback to retry the original request.
        private fun ErrorInfo.singleAction(context: Context): Pair<ErrorAction, Intent>? {
            presentation.recovery?.let { return it to it.intent(context) }
            return if (presentation.reportable) ErrorAction.Report to getErrorActivityIntent(context, this)
            else null
        }

        private fun showSnackbar(context: Context, rootView: View?, errorInfo: ErrorInfo) {
            if (!ErrorDisplayPolicy.shouldShowSnackbar(context, errorInfo.impact)) return
            if (rootView == null || findSuitableParent(rootView) == null) {
                // fallback to showing a notification if no root view is available
                createNotification(context, errorInfo)
                return
            }
            val error = errorInfo.presentation
            val snackbar = Snackbar.make(rootView, error.getMessage(context), Snackbar.LENGTH_LONG)
                .setActionTextColor(Color.YELLOW)
            errorInfo.singleAction(context)?.let { (action, intent) ->
                snackbar.setAction(context.getString(action.label).uppercase()) {
                    context.startActivity(intent)
                }
            }
            snackbar.show()
        }

        private fun findSuitableParent(passedView: View): ViewGroup? {
            var view: View? = passedView
            var fallback: ViewGroup? = null
            do {
                if (view is CoordinatorLayout) {
                    // We've found a CoordinatorLayout, use it
                    return view
                } else if (view is FrameLayout) {
                    fallback = if (view.getId() == android.R.id.content) {
                        // If we've hit the decor content view, then we didn't find a CoL in the
                        // hierarchy, so use it.
                        return view
                    } else {
                        // It's not the content view but we'll use it as our fallback
                        view
                    }
                }
                if (view != null) {
                    // Else, we will loop and crawl up the view hierarchy and try to find a parent
                    val parent = view.parent
                    view = if (parent is View) parent else null
                }
            } while (view != null)

            // If we reach here then we didn't find a CoL or a suitable content view so we'll fallback
            return fallback
        }
    }
}
