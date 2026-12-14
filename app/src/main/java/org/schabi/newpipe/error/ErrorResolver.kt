package org.schabi.newpipe.error

import androidx.annotation.StringRes
import org.schabi.newpipe.R
import org.schabi.newpipe.error.ErrorPresentation.Kind
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AccessRestrictedException
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.AntiBotException
import org.schabi.newpipe.extractor.exceptions.AntiBotLoginRequiredException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.exceptions.EnvironmentException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.LiveNotStartException
import org.schabi.newpipe.extractor.exceptions.NeedLoginException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SoundCloudGoPlusContentException
import org.schabi.newpipe.extractor.exceptions.VideoNotReleaseException
import org.schabi.newpipe.extractor.exceptions.WebViewUnavailableException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor.DeobfuscateException
import org.schabi.newpipe.ktx.isNetworkRelated
import org.schabi.newpipe.player.PlayerError
import org.schabi.newpipe.settings.SettingsActivity

object ErrorResolver {
    /** Only the failure supplied by the caller determines retry eligibility. */
    @JvmStatic
    fun retryPolicy(error: Throwable?): RetryPolicy = when (error) {
        is ContentNotAvailableException, is ContentNotSupportedException,
        is PrivateContentException -> RetryPolicy.NEVER
        is AccessRestrictedException -> RetryPolicy.MANUAL
        is WebViewUnavailableException ->
            if (error.isRetryable) RetryPolicy.MANUAL else RetryPolicy.NEVER
        else -> if (error?.isNetworkRelated == true) RetryPolicy.AUTOMATIC else RetryPolicy.MANUAL
    }

    @JvmStatic
    @JvmOverloads
    fun resolve(
        throwable: Throwable?,
        action: UserAction? = null,
        serviceId: Int? = null
    ): ErrorPresentation {
        val retry = retryPolicy(throwable)
        return when (throwable) {
            is AntiBotException -> ErrorPresentation(
                AntiBotHints.hintRes(throwable), retry, Kind.ANTI_BOT,
                serviceName = AntiBotHints.serviceName(throwable),
                recovery = when (throwable) {
                    is ReCaptchaException -> ErrorAction.Verify(throwable.challengeUrl)
                    is AntiBotLoginRequiredException -> loginAction(throwable.serviceId)
                    else -> null
                },
                reportable = throwable !is AntiBotLoginRequiredException && throwable !is ReCaptchaException
            )
            is AccountTerminatedException -> ErrorPresentation(
                R.string.account_terminated, retry, Kind.CONTENT,
                serviceName = serviceId?.let { ServiceList.getById(it)?.serviceInfo?.name },
                explanation = throwable.message?.takeIf { it.isNotEmpty() },
                reportable = false
            )
            is ContentNotAvailableException ->
                ErrorPresentation(contentMessage(throwable), retry, Kind.CONTENT, reportable = false)
            is AccessRestrictedException -> accessPresentation(throwable, retry, serviceId)
            is ContentNotSupportedException ->
                ErrorPresentation(R.string.content_not_supported_new, retry, Kind.UNSUPPORTED)
            is WebViewUnavailableException ->
                ErrorPresentation(R.string.webview_unavailable_youtube_hint, retry, Kind.ENVIRONMENT)
            is EnvironmentException ->
                ErrorPresentation(R.string.error_snackbar_message, retry, Kind.ENVIRONMENT)
            else -> if (throwable?.isNetworkRelated == true) {
                ErrorPresentation(R.string.network_error, retry, Kind.NETWORK, reportable = false)
            } else {
                ErrorPresentation(message(throwable, action), retry)
            }
        }
    }

    @StringRes
    private fun contentMessage(error: ContentNotAvailableException): Int = when (error) {
        is LiveNotStartException -> R.string.live_not_started
        is VideoNotReleaseException -> R.string.video_not_released
        else -> R.string.content_not_available
    }

    private fun loginAction(serviceId: Int?): ErrorAction.Login? =
        serviceId?.takeIf { it >= 0 && SettingsActivity.hasAccountSettings(it) }
            ?.let { ErrorAction.Login(it) }

    private fun accessPresentation(
        error: AccessRestrictedException,
        retry: RetryPolicy,
        serviceId: Int?
    ): ErrorPresentation {
        val message = when (error) {
            is NeedLoginException -> R.string.need_login_hint
            is AgeRestrictedContentException -> R.string.restricted_video_no_stream_new
            is GeographicRestrictionException -> R.string.georestricted_content
            is PrivateContentException -> R.string.private_content_new
            is SoundCloudGoPlusContentException -> R.string.soundcloud_go_plus_content_new
            is YoutubeMusicPremiumContentException -> R.string.youtube_music_premium_required
            is PaidContentException -> R.string.paid_access_required
            else -> return ErrorPresentation(R.string.access_restricted, retry, Kind.ACCESS)
        }
        val login = when (error) {
            is NeedLoginException, is PaidContentException, is AgeRestrictedContentException ->
                loginAction(serviceId)
            else -> null
        }
        return ErrorPresentation(message, retry, Kind.ACCESS, recovery = login, reportable = false)
    }

    @StringRes
    private fun message(throwable: Throwable?, action: UserAction?): Int = when (throwable) {
        is DeobfuscateException -> R.string.youtube_signature_deobfuscation_error
        is ParsingException -> R.string.parsing_error
        is ExtractionException -> R.string.error_snackbar_message
        is PlayerError -> when (throwable.type) {
            PlayerError.Type.SOURCE -> R.string.player_stream_failure
            PlayerError.Type.UNEXPECTED -> R.string.player_recoverable_failure
            PlayerError.Type.RENDERER -> R.string.decoder_init_failure
            else -> R.string.player_unrecoverable_failure
        }
        else -> when (action) {
            UserAction.UI_ERROR -> R.string.app_ui_crash
            UserAction.REQUESTED_COMMENTS -> R.string.error_unable_to_load_comments
            UserAction.SUBSCRIPTION_CHANGE -> R.string.subscription_change_failed
            UserAction.SUBSCRIPTION_UPDATE -> R.string.subscription_update_failed
            UserAction.LOAD_IMAGE -> R.string.could_not_load_thumbnails
            UserAction.DOWNLOAD_OPEN_DIALOG -> R.string.could_not_setup_download_menu
            else -> R.string.error_snackbar_message
        }
    }
}
