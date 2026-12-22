package org.schabi.newpipe.info_list.dialog;

import static org.schabi.newpipe.MainActivity.DEBUG;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.annotation.StringRes;

import org.schabi.newpipe.App;
import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

import java.util.ArrayList;
import java.util.List;
import java.util.EnumMap;
import java.util.Map;

/**
 * Dialog for a {@link StreamInfoItem}.
 * The dialog's content are actions that can be performed on the {@link StreamInfoItem}.
 * This dialog is mostly used for longpress context menus.
 */
public final class InfoItemDialog {
    private static final String TAG = Build.class.getSimpleName();
    /**
     * Ideally, {@link InfoItemDialog} would extend {@link AlertDialog}.
     * However, extending {@link AlertDialog} requires many additional lines
     * and brings more complexity to this class, especially the constructor.
     * To circumvent this, an {@link AlertDialog.Builder} is used in the constructor.
     * Its result is stored in this class variable to allow access via the {@link #show()} method.
     */
    private final AlertDialog dialog;

    private InfoItemDialog(@NonNull final Activity activity,
                           @NonNull final Fragment fragment,
                           @NonNull final StreamInfoItem info,
                           @NonNull final List<StreamDialogEntry> entries) {

        // Create the dialog's title
        final View bannerView = View.inflate(activity, R.layout.dialog_title, null);
        bannerView.setSelected(true);

        final TextView titleView = bannerView.findViewById(R.id.itemTitleView);
        titleView.setText(info.getName());

        final TextView detailsView = bannerView.findViewById(R.id.itemAdditionalDetails);
        if (info.getUploaderName() != null) {
            detailsView.setText(info.getUploaderName());
            detailsView.setVisibility(View.VISIBLE);
        } else {
            detailsView.setVisibility(View.GONE);
        }

        // Get the entry's descriptions which are displayed in the dialog
        final String[] items = entries.stream()
                .map(entry -> entry.getString(activity)).toArray(String[]::new);

        // Call an entry's action / onClick method when the entry is selected.
        final DialogInterface.OnClickListener action = (d, index) -> {
            if (fragment.getView() == null
                    || !fragment.getViewLifecycleOwner().getLifecycle().getCurrentState()
                    .isAtLeast(Lifecycle.State.STARTED)) {
                return;
            }
            entries.get(index).action.onClick(fragment, info);
        };

        dialog = new AlertDialog.Builder(activity)
                .setCustomTitle(bannerView)
                .setItems(items, action)
                .create();

        final Lifecycle viewLifecycle = fragment.getViewLifecycleOwner().getLifecycle();
        viewLifecycle.addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onDestroy(@NonNull final LifecycleOwner owner) {
                dialog.dismiss();
                viewLifecycle.removeObserver(this);
            }
        });

    }

    public void show() {
        dialog.show();
    }

    /** Page-specific entries go between playback actions and the remaining shared actions. */
    public static class Builder {
        private final Activity activity;
        private final StreamInfoItem infoItem;
        private final StreamActionContext target;
        private final List<StreamDialogEntry> customEntries = new ArrayList<>();
        private final Map<StreamAction, StreamDialogEntry.StreamDialogEntryAction> overrides =
                new EnumMap<>(StreamAction.class);

        public Builder(final Activity activity,
                       final Context context,
                       @NonNull final Fragment fragment,
                       @NonNull final StreamInfoItem infoItem,
                       @NonNull final CompositeDisposable disposables) {
            if (activity == null || context == null || context.getResources() == null) {
                if (DEBUG) {
                    Log.d(TAG, "activity, context or resources is null: activity = "
                            + activity + ", context = " + context);
                }
                throw new IllegalArgumentException("activity, context or resources is null");
            }
            this.activity = activity;
            this.infoItem = infoItem;
            this.target = StreamActionContext.single(fragment, disposables, infoItem);
        }

        public Builder addEntry(@StringRes final int title,
                                @NonNull final StreamDialogEntry.StreamDialogEntryAction action) {
            customEntries.add(new StreamDialogEntry(title, action));
            return this;
        }

        public Builder setAction(@NonNull final StreamAction entry,
                                 @NonNull final StreamDialogEntry.StreamDialogEntryAction action) {
            overrides.put(entry, action);
            return this;
        }

        public InfoItemDialog create() {
            final List<StreamDialogEntry> entries = new ArrayList<>();
            final List<StreamDialogEntry> remaining = new ArrayList<>();
            for (final StreamAction action : StreamAction.values()) {
                if (action.isVisible(target)) {
                    final StreamDialogEntry entry = new StreamDialogEntry(action.getTitle(),
                            overrides.getOrDefault(action, (f, item) -> action.execute(target)));
                    (action.getPlayback() ? entries : remaining).add(entry);
                }
            }
            entries.addAll(customEntries);
            entries.addAll(remaining);
            return new InfoItemDialog(activity, target.getFragment(), infoItem, entries);
        }

        public static void reportErrorDuringInitialization(final Throwable throwable,
                                                           final InfoItem item) {
            ErrorUtil.showSnackbar(App.getApp().getBaseContext(), new ErrorInfo(
                    throwable,
                    UserAction.OPEN_INFO_ITEM_DIALOG,
                    "none",
                    item.getServiceId()));
        }
    }
}
