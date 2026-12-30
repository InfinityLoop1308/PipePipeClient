package org.schabi.newpipe.error

import android.content.Context
import android.content.Intent
import android.os.Parcelable
import androidx.annotation.StringRes
import kotlinx.parcelize.Parcelize
import org.schabi.newpipe.R
import org.schabi.newpipe.settings.SettingsActivity

/** AUTOMATIC also permits an explicit retry from the error panel. */
enum class RetryPolicy { NEVER, MANUAL, AUTOMATIC }

/** Keep resource IDs and action arguments, not localized text, exceptions or callbacks. */
@Parcelize
data class ErrorPresentation(
    @StringRes val messageId: Int,
    val retryPolicy: RetryPolicy,
    val kind: Kind = Kind.OTHER,
    val serviceName: String? = null,
    val explanation: String? = null,
    val recovery: ErrorAction.Recovery? = null,
    val reportable: Boolean = true,
    @StringRes val titleId: Int? = null
) : Parcelable {
    enum class Kind { NETWORK, CONTENT, ACCESS, ENVIRONMENT, ANTI_BOT, OTHER }

    val actions: List<ErrorAction>
        get() = buildList {
            if (recovery != null) add(recovery) else if (reportable) add(ErrorAction.Report)
            if (retryPolicy != RetryPolicy.NEVER) add(ErrorAction.Retry)
            if (recovery != null && reportable) add(ErrorAction.Report)
        }

    fun getMessage(context: Context): String = if (kind == Kind.ANTI_BOT) {
        context.getString(messageId, serviceName ?: context.getString(R.string.anti_bot_unknown_service))
    } else {
        context.getString(messageId)
    }
}

@Parcelize
sealed class ErrorAction : Parcelable {
    @get:StringRes
    abstract val label: Int

    data object Retry : ErrorAction() {
        override val label get() = R.string.retry
    }

    data object Report : ErrorAction() {
        override val label get() = R.string.error_snackbar_action
    }

    @Parcelize
    sealed class Recovery : ErrorAction() {
        abstract fun intent(context: Context): Intent
    }

    data object OpenPlayerSettings : Recovery() {
        override val label get() = R.string.settings_category_exoplayer_title
        override fun intent(context: Context) = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_EXOPLAYER, true)
    }

    data object ChangeYoutubeEndpoint : Recovery() {
        override val label get() = R.string.youtube_endpoint_change_action
        override fun intent(context: Context) = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_YOUTUBE_ENDPOINT, true)
    }

    data class Login(val serviceId: Int) : Recovery() {
        override val label get() = R.string.anti_bot_login_action
        override fun intent(context: Context) = Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_ACCOUNT_SERVICE_ID, serviceId)
    }

    data class Verify(val challengeUrl: String) : Recovery() {
        override val label get() = R.string.anti_bot_captcha_action
        override fun intent(context: Context) = Intent(context, ReCaptchaActivity::class.java)
            .putExtra(ReCaptchaActivity.RECAPTCHA_URL_EXTRA, challengeUrl)
    }
}
