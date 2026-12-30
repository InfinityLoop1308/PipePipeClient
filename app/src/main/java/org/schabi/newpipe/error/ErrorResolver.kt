package org.schabi.newpipe.error

import androidx.annotation.StringRes
import org.schabi.newpipe.R
import org.schabi.newpipe.error.ErrorPresentation.Kind
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AccessRestrictedException
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.AntiBotException
import org.schabi.newpipe.extractor.exceptions.AntiBotLoginRequiredException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.EnvironmentException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.LiveNotStartException
import org.schabi.newpipe.extractor.exceptions.NeedLoginException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.VideoNotReleaseException
import org.schabi.newpipe.extractor.exceptions.WebViewUnavailableException
import org.schabi.newpipe.ktx.isNetworkRelated
import org.schabi.newpipe.player.PlayerError
import org.schabi.newpipe.settings.SettingsActivity

object ErrorResolver {
    private fun isNetworkError(error: Throwable?): Boolean = error?.isNetworkRelated == true ||
        (error is PlayerError && error.type == PlayerError.Type.NETWORK)

    /** Only the failure supplied by the caller determines retry eligibility. */
    @JvmStatic
    fun retryPolicy(error: Throwable?): RetryPolicy = when (error) {
        is ContentNotAvailableException, is PrivateContentException -> RetryPolicy.NEVER
        is AccessRestrictedException -> RetryPolicy.MANUAL
        is WebViewUnavailableException ->
            if (error.isRetryable) RetryPolicy.AUTOMATIC else RetryPolicy.NEVER
        else -> if (isNetworkError(error)) RetryPolicy.AUTOMATIC else RetryPolicy.MANUAL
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
            is AntiBotException -> antiBotPresentation(retry, AntiBotHints.serviceName(throwable), throwable)
            is AccountTerminatedException -> ErrorPresentation(
                R.string.account_terminated, retry, Kind.CONTENT,
                serviceName = serviceId?.let { ServiceList.getById(it)?.serviceInfo?.name },
                explanation = throwable.message?.takeIf { it.isNotEmpty() },
                reportable = false
            )
            is ContentNotAvailableException -> ErrorPresentation(
                contentMessage(throwable), retry, Kind.CONTENT,
                reportable = throwable.javaClass == ContentNotAvailableException::class.java
            )
            is AccessRestrictedException -> accessPresentation(throwable, retry, serviceId)
            is WebViewUnavailableException -> if (throwable.isRetryable) {
                ErrorPresentation(R.string.webview_unavailable_youtube_hint, retry, Kind.ENVIRONMENT)
            } else {
                ErrorPresentation(R.string.webview_provider_missing, retry, Kind.ENVIRONMENT, reportable = false)
            }
            is EnvironmentException ->
                ErrorPresentation(R.string.error_snackbar_message, retry, Kind.ENVIRONMENT)
            else -> when {
                isNetworkError(throwable) ->
                    ErrorPresentation(R.string.network_error, retry, Kind.NETWORK, reportable = false)
                throwable is PlayerError -> playerPresentation(throwable, retry, serviceId)
                else -> ErrorPresentation(message(throwable, action), retry)
            }
        }
    }

    private fun antiBotPresentation(
        retry: RetryPolicy,
        serviceName: String?,
        error: AntiBotException? = null
    ) = ErrorPresentation(
        error?.let(AntiBotHints::hintRes) ?: R.string.anti_bot_hint, retry, Kind.ANTI_BOT,
        serviceName = serviceName,
        recovery = when (error) {
            is ReCaptchaException -> ErrorAction.Verify(error.challengeUrl)
            is AntiBotLoginRequiredException -> loginAction(error.serviceId)
            else -> null
        },
        reportable = error !is AntiBotLoginRequiredException && error !is ReCaptchaException
    )

    private fun playerPresentation(error: PlayerError, retry: RetryPolicy, serviceId: Int?): ErrorPresentation {
        if (error.type == PlayerError.Type.ANTI_BOT) {
            // YouTube is withdrawing VisionOS, so repeated rejections there are usually caused by
            // the endpoint and not by the user's network.
            if (serviceId == ServiceList.YouTube.serviceId
                && NewPipe.getYoutubePlayerClient() == "visionos"
            ) {
                return ErrorPresentation(R.string.youtube_visionos_rejected_hint, retry,
                    recovery = ErrorAction.ChangeYoutubeEndpoint)
            }
            return antiBotPresentation(retry, serviceId?.let { ServiceList.getById(it)?.serviceInfo?.name })
        }
        error.codecIssue?.let { issue ->
            val hint = when (issue) {
                PlayerError.CodecIssue.OUTPUT_SURFACE -> R.string.media_codec_surface_workaround_hint
                PlayerError.CodecIssue.ASYNC_QUEUEING -> R.string.media_codec_async_workaround_hint
            }
            return ErrorPresentation(hint, retry, titleId = R.string.media_codec_workaround_hint_title,
                recovery = ErrorAction.OpenPlayerSettings)
        }
        return when (error.type) {
            PlayerError.Type.DECODER_INIT -> ErrorPresentation(
                R.string.player_decoder_hint, retry, titleId = R.string.decoder_init_failure
            )
            PlayerError.Type.MEDIA_PARSING -> ErrorPresentation(R.string.player_media_parsing_failure, retry)
            PlayerError.Type.SURFACE_RELEASED -> ErrorPresentation(R.string.player_surface_failure, retry)
            PlayerError.Type.RENDERER -> ErrorPresentation(R.string.player_renderer_failure, retry)
            PlayerError.Type.LIVE_WINDOW -> ErrorPresentation(R.string.player_live_window_failure, retry)
            else -> ErrorPresentation(R.string.player_stream_failure, retry)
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
        is ExtractionException -> R.string.parsing_error
        else -> when (action) {
            UserAction.UI_ERROR -> R.string.ui_operation_failed
            UserAction.SPONSORBLOCK_VOTE -> R.string.sponsor_block_vote_failed
            UserAction.SCHEDULED_BACKUP -> R.string.scheduled_backup_failed
            UserAction.REQUESTED_COMMENTS -> R.string.error_unable_to_load_comments
            UserAction.SUBSCRIPTION_CHANGE -> R.string.subscription_change_failed
            UserAction.SUBSCRIPTION_UPDATE -> R.string.subscription_update_failed
            UserAction.LOAD_IMAGE -> R.string.could_not_load_thumbnails
            UserAction.DOWNLOAD_OPEN_DIALOG -> R.string.could_not_setup_download_menu
            else -> R.string.error_snackbar_message
        }
    }
}
