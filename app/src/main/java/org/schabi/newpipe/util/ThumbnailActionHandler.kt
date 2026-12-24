package org.schabi.newpipe.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import org.schabi.newpipe.R
import org.schabi.newpipe.util.external_communication.ShareUtils

object ThumbnailActionHandler {

    @JvmStatic
    fun getConfiguredAction(context: Context, @StringRes actionKeyResId: Int): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(actionKeyResId)
        return prefs.getString(key, "default") ?: "default"
    }

    @JvmStatic
    fun hasAnyCustomAction(context: Context): Boolean {
        return getConfiguredAction(context, R.string.thumbnail_tap_action_key) != "default" ||
            getConfiguredAction(context, R.string.thumbnail_long_press_action_key) != "default" ||
            getConfiguredAction(context, R.string.thumbnail_swipe_right_action_key) != "default" ||
            getConfiguredAction(context, R.string.thumbnail_swipe_left_action_key) != "default"
    }

    @JvmStatic
    fun executeAction(
        context: Context,
        @StringRes actionKeyResId: Int,
        streamUrl: String?,
        uploaderUrl: String?,
        uploaderName: String?,
        serviceId: Int,
        fallbackAction: Runnable?
    ) {
        val action = getConfiguredAction(context, actionKeyResId)

        when (action) {
            "open_channel" -> {
                if (!uploaderUrl.isNullOrEmpty() && context is FragmentActivity) {
                    NavigationHelper.openChannelFragment(
                        context.supportFragmentManager,
                        serviceId,
                        uploaderUrl,
                        uploaderName ?: ""
                    )
                } else {
                    fallbackAction?.run()
                }
            }
            "open_browser" -> {
                if (!streamUrl.isNullOrEmpty()) {
                    ShareUtils.openUrlInBrowser(context, streamUrl)
                }
            }
            "share_url" -> {
                if (!streamUrl.isNullOrEmpty()) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, streamUrl)
                    }
                    context.startActivity(Intent.createChooser(sendIntent, null))
                }
            }
            "custom_app_1" -> {
                sendToCustomApp(
                    context = context,
                    streamUrl = streamUrl,
                    packageKeyResId = R.string.thumbnail_custom_app_package_1_key,
                    emptySummaryResId = R.string.thumbnail_custom_app_package_1_summary
                )
            }
            "custom_app_2" -> {
                sendToCustomApp(
                    context = context,
                    streamUrl = streamUrl,
                    packageKeyResId = R.string.thumbnail_custom_app_package_2_key,
                    emptySummaryResId = R.string.thumbnail_custom_app_package_2_summary
                )
            }
            else -> fallbackAction?.run()
        }
    }

    private fun sendToCustomApp(
        context: Context,
        streamUrl: String?,
        @StringRes packageKeyResId: Int,
        @StringRes emptySummaryResId: Int
    ) {
        if (streamUrl.isNullOrEmpty()) return

        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val pkgKey = context.getString(packageKeyResId)
        val targetPackage = prefs.getString(pkgKey, "")?.trim()

        if (!targetPackage.isNullOrEmpty()) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, streamUrl)
                setPackage(targetPackage)
            }
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                intent.setPackage(null)
                context.startActivity(Intent.createChooser(intent, null))
            }
        } else {
            Toast.makeText(context, emptySummaryResId, Toast.LENGTH_SHORT).show()
        }
    }
}
