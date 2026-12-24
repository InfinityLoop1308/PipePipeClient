package org.schabi.newpipe.fragments;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import org.schabi.newpipe.BaseFragment;
import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorAction;
import org.schabi.newpipe.error.ErrorImpact;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorPanelHelper;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.ReCaptchaActivity;
import org.schabi.newpipe.util.InfoCache;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.schabi.newpipe.ktx.ViewUtils.animate;

public abstract class BaseStateFragment<I> extends BaseFragment implements ViewContract<I> {
    protected AtomicBoolean wasLoading = new AtomicBoolean();
    protected AtomicBoolean isLoading = new AtomicBoolean();

    @Nullable
    private View emptyStateView;
    @Nullable
    private ProgressBar loadingProgressBar;

    private ErrorPanelHelper errorPanelHelper;
    @Nullable
    protected ErrorInfo lastPanelError = null;

    @Override
    public void onViewCreated(@NonNull final View rootView, final Bundle savedInstanceState) {
        super.onViewCreated(rootView, savedInstanceState);
        doInitialLoadLogic();
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("wasLoading", wasLoading.get());
        outState.putParcelable("lastPanelError", lastPanelError);
    }

    @Override
    protected void onRestoreInstanceState(@NonNull final Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        wasLoading = new AtomicBoolean(savedInstanceState.getBoolean("wasLoading", false));
        lastPanelError = savedInstanceState.getParcelable("lastPanelError");
    }

    @Override
    public void onPause() {
        super.onPause();
        wasLoading.set(isLoading.get());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (lastPanelError != null) {
            errorPanelHelper.show(lastPanelError.getPresentation(), true);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Init
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);
        emptyStateView = rootView.findViewById(R.id.empty_state_view);
        loadingProgressBar = rootView.findViewById(R.id.loading_progress_bar);
        errorPanelHelper = new ErrorPanelHelper(rootView, this::onErrorAction);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (errorPanelHelper != null) {
            errorPanelHelper.dispose();
            errorPanelHelper = null;
        }
    }

    private void onErrorAction(final ErrorAction action) {
        if (action == ErrorAction.Retry.INSTANCE) {
            onRetryButtonClicked();
        } else if (action == ErrorAction.Report.INSTANCE && lastPanelError != null) {
            ErrorUtil.openActivity(requireContext(), lastPanelError);
        } else if (action instanceof ErrorAction.Verify) {
            startActivityForResult(((ErrorAction.Verify) action).intent(requireContext()),
                    ReCaptchaActivity.RECAPTCHA_REQUEST);
        } else if (action instanceof ErrorAction.Recovery) {
            startActivity(((ErrorAction.Recovery) action).intent(requireContext()));
        }
    }

    protected void onRetryButtonClicked() {
        reloadContent();
    }

    public void reloadContent() {
        startLoading(true);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Load
    //////////////////////////////////////////////////////////////////////////*/

    protected void doInitialLoadLogic() {
        startLoading(true);
    }

    protected void startLoading(final boolean forceLoad) {
        if (DEBUG) {
            Log.d(TAG, "startLoading() called with: forceLoad = [" + forceLoad + "]");
        }
        showLoading();
        isLoading.set(true);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Contract
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void showLoading() {
        if (emptyStateView != null) {
            animate(emptyStateView, false, 150);
        }
        if (loadingProgressBar != null) {
            animate(loadingProgressBar, true, 400);
        }
        hideErrorPanel();
    }

    @Override
    public void hideLoading() {
        if (emptyStateView != null) {
            animate(emptyStateView, false, 150);
        }
        if (loadingProgressBar != null) {
            animate(loadingProgressBar, false, 0);
        }
        hideErrorPanel();
    }

    public void showEmptyState() {
        isLoading.set(false);
        if (emptyStateView != null) {
            animate(emptyStateView, true, 200);
        }
        if (loadingProgressBar != null) {
            animate(loadingProgressBar, false, 0);
        }
        hideErrorPanel();
    }

    @Override
    public void handleResult(final I result) {
        if (DEBUG) {
            Log.d(TAG, "handleResult() called with: result = [" + result + "]");
        }
        hideLoading();
    }

    @Override
    public void handleError() {
        isLoading.set(false);
        InfoCache.getInstance().clearCache();
        if (emptyStateView != null) {
            animate(emptyStateView, false, 150);
        }
        if (loadingProgressBar != null) {
            animate(loadingProgressBar, false, 0);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Error handling
    //////////////////////////////////////////////////////////////////////////*/

    public final void showError(final ErrorInfo errorInfo) {
        if (isDetached() || isRemoving() || errorPanelHelper == null) {
            return;
        }
        // Enabling diagnostics must never turn a warning into a page transition.
        if (errorInfo.getImpact() != ErrorImpact.ERROR) {
            showSnackBarError(errorInfo);
            return;
        }
        if (errorPanelHelper.scheduleAutomaticRetry(errorInfo.getPresentation())) {
            isLoading.set(true);
            return;
        }
        handleError();
        lastPanelError = errorInfo;
        errorPanelHelper.show(errorInfo.getPresentation(), isResumed());
    }

    public final void showTextError(@NonNull final String errorString) {
        if (isDetached() || isRemoving() || errorPanelHelper == null) {
            return;
        }
        handleError();
        lastPanelError = null;
        errorPanelHelper.showTextError(errorString);
    }

    public final void hideErrorPanel() {
        if (errorPanelHelper != null) {
            errorPanelHelper.hide();
        }
        lastPanelError = null;
    }

    public final boolean isErrorPanelVisible() {
        return errorPanelHelper != null && errorPanelHelper.isVisible();
    }

    /**
     * Directly calls {@link ErrorUtil#showSnackbar(Fragment, ErrorInfo)}, that shows a snackbar if
     * a valid view can be found, otherwise creates an error report notification.
     *
     * @param errorInfo The error information
     */
    public void showSnackBarError(final ErrorInfo errorInfo) {
        if (DEBUG) {
            Log.d(TAG, "showSnackBarError() called with: errorInfo = [" + errorInfo + "]");
        }
        if (!isAdded()) {
            // An asynchronous request, e.g. a thumbnail, failed after the page was closed.
            return;
        }
        ErrorUtil.showSnackbar(this, errorInfo);
    }
}
