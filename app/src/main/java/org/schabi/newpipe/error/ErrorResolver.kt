package org.schabi.newpipe.error

import androidx.annotation.StringRes
import org.schabi.newpipe.R
import org.schabi.newpipe.error.ErrorAction.Report
import org.schabi.newpipe.error.ErrorAction.Retry
import org.schabi.newpipe.error.ErrorPresentation.Kind
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.AccessRestrictedException
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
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

object ErrorResolver {
    @JvmStatic
    @JvmOverloads
    fun resolve(
        throwable: Throwable?,
        action: UserAction? = null,
        serviceId: Int? = null
    ): ErrorPresentation {
        AntiBotHints.find(throwable)?.let { block ->
            val actions = when (block) {
                is ReCaptchaException -> listOf(ErrorAction.Verify(block.challengeUrl), Retry, Report)
                is AntiBotLoginRequiredException -> listOf(ErrorAction.Login(block.serviceId), Retry, Report)
                else -> listOf(Report, Retry)
            }
            return ErrorPresentation(
                AntiBotHints.hintRes(block), actions, Kind.ANTI_BOT, AntiBotHints.serviceName(block)
            )
        }
        return when {
            throwable is AccountTerminatedException -> ErrorPresentation(
                R.string.account_terminated, emptyList(), Kind.CONTENT,
                serviceName = serviceId?.let { ServiceList.getById(it)?.serviceInfo?.name },
                explanation = throwable.message?.takeIf { it.isNotEmpty() }
            )
            throwable is ContentNotAvailableException -> ErrorPresentation(
                contentMessage(throwable), listOf(Report), Kind.CONTENT
            )
            throwable is AccessRestrictedException -> ErrorPresentation(
                accessMessage(throwable),
                if (throwable is NeedLoginException) listOf(Report, Retry) else listOf(Report),
                Kind.ACCESS
            )
            throwable is ContentNotSupportedException -> ErrorPresentation(
                R.string.content_not_supported_new, listOf(Report), Kind.UNSUPPORTED
            )
            throwable is WebViewUnavailableException -> ErrorPresentation(
                R.string.webview_unavailable_youtube_hint,
                if (throwable.isRetryable) listOf(Report, Retry) else listOf(Report),
                Kind.ENVIRONMENT
            )
            throwable is EnvironmentException ->
                ErrorPresentation(R.string.error_snackbar_message, kind = Kind.ENVIRONMENT)
            throwable?.isNetworkRelated == true ->
                ErrorPresentation(R.string.network_error, kind = Kind.NETWORK)
            else -> ErrorPresentation(message(throwable, action))
        }
    }

    @StringRes
    private fun contentMessage(error: ContentNotAvailableException): Int = when (error) {
        is LiveNotStartException -> R.string.live_not_started
        is VideoNotReleaseException -> R.string.video_not_released
        else -> R.string.content_not_available
    }

    @StringRes
    private fun accessMessage(error: AccessRestrictedException): Int = when (error) {
        is NeedLoginException -> R.string.need_login_hint
        is AgeRestrictedContentException -> R.string.restricted_video_no_stream_new
        is GeographicRestrictionException -> R.string.georestricted_content
        is PrivateContentException -> R.string.private_content_new
        is SoundCloudGoPlusContentException -> R.string.soundcloud_go_plus_content_new
        is YoutubeMusicPremiumContentException -> R.string.youtube_music_premium_content_new
        is PaidContentException -> R.string.paid_content_new
        else -> R.string.content_not_available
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
