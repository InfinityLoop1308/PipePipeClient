package org.schabi.newpipe.error

import android.content.Context
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.annotation.Nullable
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.jakewharton.rxbinding4.view.clicks
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.LiveNotStartException
import org.schabi.newpipe.extractor.exceptions.AntiBotLoginRequiredException
import org.schabi.newpipe.extractor.exceptions.NeedLoginException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SoundCloudGoPlusContentException
import org.schabi.newpipe.extractor.exceptions.WebViewUnavailableException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.utils.Utils.isNullOrEmpty
import org.schabi.newpipe.ktx.animate
import org.schabi.newpipe.ktx.isInterruptedCaused
import org.schabi.newpipe.ktx.isNetworkRelated
import org.schabi.newpipe.util.ServiceHelper
import java.util.concurrent.TimeUnit

class ErrorPanelHelper(
    private val fragment: Fragment,
    private val rootView: View,
    onRetry: Runnable
) {
    private val context: Context = rootView.context!!

    private val errorPanelRoot: View = rootView.findViewById(R.id.error_panel)

    // The error panel is overlaid on top of the item list. As the list usually fills the
    // whole fragment, the panel's buttons are geometrically inside its bounds, so the
    // FocusFinder never considers them as candidates while the list can take focus. On a
    // TV this traps the D-pad on the (possibly empty) list and the buttons can never be
    // reached. The list is therefore made non-focusable while the panel is shown.
    private val itemsList: View? = rootView.findViewById(R.id.items_list)
    private val listWasFocusable: Boolean = itemsList?.isFocusable ?: false

    // the only element that is visible by default
    private val errorTextView: TextView =
        errorPanelRoot.findViewById(R.id.error_message_view)
    private val errorServiceInfoTextView: TextView =
        errorPanelRoot.findViewById(R.id.error_message_service_info_view)
    private val errorServiceExplanationTextView: TextView =
        errorPanelRoot.findViewById(R.id.error_message_service_explanation_view)
    private val errorActionButton: Button =
        errorPanelRoot.findViewById(R.id.error_action_button)
    private val errorRetryButton: Button =
        errorPanelRoot.findViewById(R.id.error_retry_button)
    private val errorReportButton: Button =
        errorPanelRoot.findViewById(R.id.error_report_button)

    private var errorDisposable: Disposable? = null

    init {
        errorDisposable = errorRetryButton.clicks()
            .debounce(300, TimeUnit.MILLISECONDS)
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe { onRetry.run() }
    }

    private fun ensureDefaultVisibility() {
        errorTextView.isVisible = true

        errorServiceInfoTextView.isVisible = false
        errorServiceExplanationTextView.isVisible = false
        errorActionButton.isVisible = false
        errorRetryButton.isVisible = false
        errorReportButton.isVisible = false
    }

    fun showError(errorInfo: ErrorInfo) {
        if (!ErrorDisplayPolicy.shouldDisplay(context, errorInfo.impact)) return

        if (errorInfo.throwable != null && errorInfo.throwable!!.isInterruptedCaused) {
            if (DEBUG) {
                Log.w(TAG, "onError() isInterruptedCaused! = [$errorInfo.throwable]")
            }
            return
        }

        ensureDefaultVisibility()

        val antiBot = AntiBotHints.find(errorInfo.throwable)
        if (antiBot is ReCaptchaException) {
            errorTextView.text = AntiBotHints.message(context, antiBot)

            showAndSetErrorButtonAction(
                AntiBotHints.actionRes(antiBot)!!
            ) {
                fragment.startActivityForResult(
                    AntiBotHints.actionIntent(context, antiBot)!!,
                    ReCaptchaActivity.RECAPTCHA_REQUEST
                )
                errorActionButton.setOnClickListener(null)
            }

            errorRetryButton.isVisible = true
            showAndSetErrorReportButton(errorInfo)
        } else if (antiBot is AntiBotLoginRequiredException) {
            errorTextView.text = AntiBotHints.message(context, antiBot)

            showAndSetErrorButtonAction(
                AntiBotHints.actionRes(antiBot)!!
            ) {
                context.startActivity(AntiBotHints.actionIntent(context, antiBot))
            }

            errorRetryButton.isVisible = true
            showAndSetErrorReportButton(errorInfo)
        } else if (errorInfo.throwable is AccountTerminatedException) {

            errorTextView.setText(R.string.account_terminated)

            if (!isNullOrEmpty((errorInfo.throwable as AccountTerminatedException).message)) {
                errorServiceInfoTextView.text = context.resources.getString(
                    R.string.service_provides_reason,
                    NewPipe.getNameOfService(ServiceHelper.getSelectedServiceId(context))
                )
                errorServiceInfoTextView.isVisible = true

                errorServiceExplanationTextView.text =
                    (errorInfo.throwable as AccountTerminatedException).message
                errorServiceExplanationTextView.isVisible = true
            }
        } else {
            showAndSetErrorButtonAction(
                R.string.error_snackbar_action
            ) {
                ErrorUtil.openActivity(context, errorInfo)
            }

            errorTextView.text = getExceptionMessage(context, errorInfo.throwable)

            val throwable = errorInfo.throwable
            if (throwable !is ContentNotAvailableException &&
                throwable !is ContentNotSupportedException &&
                (throwable !is WebViewUnavailableException || throwable.isRetryable)
            ) {
                // show retry button only for content which is not unavailable or unsupported
                errorRetryButton.isVisible = true
            }
        }

        setRootVisible()
    }

    /**
     * Shows the errorButtonAction, sets a text into it and sets the click listener.
     */
    private fun showAndSetErrorButtonAction(
        @StringRes resid: Int,
        @Nullable listener: View.OnClickListener
    ) {
        errorActionButton.isVisible = true
        errorActionButton.setText(resid)
        errorActionButton.setOnClickListener(listener)
    }

    /**
     * Shows the report button, used alongside an anti-bot resolve action so the user can still
     * report the block.
     */
    private fun showAndSetErrorReportButton(errorInfo: ErrorInfo) {
        errorReportButton.isVisible = true
        errorReportButton.setOnClickListener { ErrorUtil.openActivity(context, errorInfo) }
    }

    fun showTextError(errorString: String) {
        ensureDefaultVisibility()

        errorTextView.text = errorString

        setRootVisible()
    }

    private fun setRootVisible() {
        val button = firstVisibleErrorButton()
        if (button != null) {
            // The list is geometrically covering the panel's buttons, so it has to give up
            // focus while the panel is shown, otherwise a D-pad can never reach them.
            itemsList?.isFocusable = false
        }
        errorPanelRoot.animate(true, 300)

        // Only the fragment which is currently shown (resumed) is allowed to take focus:
        // with an offscreen tab of the main pager the focus must stay where it is.
        if (fragment.isResumed) {
            button?.requestFocus()
        }
    }

    private fun firstVisibleErrorButton(): Button? = when {
        errorActionButton.isVisible -> errorActionButton
        errorRetryButton.isVisible -> errorRetryButton
        errorReportButton.isVisible -> errorReportButton
        else -> null
    }

    fun hide() {
        errorActionButton.setOnClickListener(null)
        errorReportButton.setOnClickListener(null)
        itemsList?.isFocusable = listWasFocusable
        errorPanelRoot.animate(false, 150)
    }

    fun isVisible(): Boolean {
        return errorPanelRoot.isVisible
    }

    fun dispose() {
        errorActionButton.setOnClickListener(null)
        errorRetryButton.setOnClickListener(null)
        errorReportButton.setOnClickListener(null)
        itemsList?.isFocusable = listWasFocusable
        errorDisposable?.dispose()
    }

    companion object {
        val TAG: String = ErrorPanelHelper::class.simpleName!!
        val DEBUG: Boolean = MainActivity.DEBUG

        /** @return the description of [throwable], with the service named for anti-bot blocks */
        @JvmStatic
        fun getExceptionMessage(context: Context, throwable: Throwable?): String {
            AntiBotHints.find(throwable)?.let { return AntiBotHints.message(context, it) }
            return context.getString(getExceptionDescription(throwable))
        }

        @StringRes
        private fun getExceptionDescription(throwable: Throwable?): Int {
            return when (throwable) {
                is NeedLoginException -> R.string.need_login_hint
                is LiveNotStartException -> R.string.live_not_started
                is AgeRestrictedContentException -> R.string.restricted_video_no_stream_new
                is GeographicRestrictionException -> R.string.georestricted_content
                is PaidContentException -> R.string.paid_content_new
                is PrivateContentException -> R.string.private_content_new
                is SoundCloudGoPlusContentException -> R.string.soundcloud_go_plus_content_new
                is YoutubeMusicPremiumContentException -> R.string.youtube_music_premium_content_new
                is WebViewUnavailableException -> R.string.webview_unavailable_youtube_hint
                is ContentNotAvailableException -> R.string.content_not_available
                is ContentNotSupportedException -> R.string.content_not_supported_new
                else -> {
                    // show retry button only for content which is not unavailable or unsupported
                    if (throwable != null && throwable.isNetworkRelated) {
                        R.string.network_error
                    } else {
                        R.string.error_snackbar_message
                    }
                }
            }
        }
    }
}
