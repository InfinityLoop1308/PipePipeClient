package org.schabi.newpipe.info_list.dialog;

import org.schabi.newpipe.extractor.utils.ServiceScopedId;
import static org.schabi.newpipe.util.NavigationHelper.openChannelFragment;
import static org.schabi.newpipe.util.SparseItemUtil.fetchItemInfoIfSparse;
import static org.schabi.newpipe.util.SparseItemUtil.fetchStreamInfoAndSaveToDatabase;
import static org.schabi.newpipe.util.SparseItemUtil.fetchUploaderUrlIfSparse;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;

import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import androidx.preference.PreferenceManager;
import org.schabi.newpipe.R;
import org.schabi.newpipe.database.subscription.SubscriptionEntity;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.local.subscription.SubscriptionManager;
import org.schabi.newpipe.util.ExtractorHelper;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.download.DownloadDialog;
import org.schabi.newpipe.local.dialog.PlaylistAppendDialog;
import org.schabi.newpipe.local.dialog.PlaylistDialog;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.util.NavigationHelper;
import org.schabi.newpipe.util.ServiceHelper;
import org.schabi.newpipe.util.dearrow.DeArrowExclusions;
import org.schabi.newpipe.util.dearrow.DeArrowSettings;
import org.schabi.newpipe.util.dearrow.DeArrowVideoId;
import org.schabi.newpipe.util.external_communication.ShareUtils;

import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;

/**
 * <p>
 *     This enum provides entries that are accepted
 *     by the {@link InfoItemDialog.Builder}.
 * </p>
 * <p>
 *     These entries contain a String {@link #resource} which is displayed in the dialog and
 *     a default {@link #action} that is executed
 *     when the entry is selected (via <code>onClick()</code>).
 *     <br/>
 *     They action can be overridden by using the Builder's
 *     {@link InfoItemDialog.Builder#setAction(
 *     StreamDialogDefaultEntry, StreamDialogEntry.StreamDialogEntryAction)}
 *     method.
 * </p>
 */
public enum StreamDialogDefaultEntry {
    SHOW_CHANNEL_DETAILS(R.string.show_channel_details, (fragment, item) -> {
        if (item.getUploaderUrl() != null && !Objects.equals(item.getUploaderUrl(), "")) {
            openChannelFragment(fragment, item, item.getUploaderUrl());
        } else {
            fetchUploaderUrlIfSparse(fragment.requireContext(), item.getServiceId(), item.getUrl(),
                    item.getUploaderUrl(), url -> openChannelFragment(fragment, item, url));
        }
    }),

    /**
     * Enqueues the stream automatically to the current PlayerType.
     */
    ENQUEUE(R.string.enqueue_stream, (fragment, item) ->
            fetchItemInfoIfSparse(fragment.requireContext(), item, singlePlayQueue ->
                NavigationHelper.enqueueOnPlayer(fragment.getContext(), singlePlayQueue))
    ),

    /**
     * Enqueues the stream automatically to the current PlayerType
     * after the currently playing stream.
     */
    ENQUEUE_NEXT(R.string.enqueue_next_stream, (fragment, item) -> {
        final Context context = fragment.requireContext();
        fetchItemInfoIfSparse(context, item, singlePlayQueue ->
            NavigationHelper.enqueueNextOnPlayer(context, singlePlayQueue));
    }),

    START_HERE_ON_BACKGROUND(R.string.start_here_on_background, (fragment, item) -> {
        final Context context = fragment.requireContext();
        fetchItemInfoIfSparse(context, item, singlePlayQueue ->
            NavigationHelper.playOnBackgroundPlayer(context, singlePlayQueue, true));
    }),

    START_HERE_ON_POPUP(R.string.start_here_on_popup, (fragment, item) -> {
        final Context context = fragment.requireContext();
        fetchItemInfoIfSparse(context, item, singlePlayQueue ->
            NavigationHelper.playOnPopupPlayer(context, singlePlayQueue, true));
    }),

    SET_AS_PLAYLIST_THUMBNAIL(R.string.set_as_playlist_thumbnail, (fragment, item) -> {
        throw new UnsupportedOperationException("This needs to be implemented manually "
                + "by using InfoItemDialog.Builder.setAction()");
    }),

    DELETE(R.string.delete, (fragment, item) -> {
        throw new UnsupportedOperationException("This needs to be implemented manually "
                + "by using InfoItemDialog.Builder.setAction()");
    }),

    /**
     * Opens a {@link PlaylistDialog} to either append the stream to a playlist
     * or create a new playlist if there are no local playlists.
     */
    APPEND_PLAYLIST(R.string.add_to_playlist, (fragment, item) ->
        PlaylistDialog.createCorrespondingDialog(
                fragment.getContext(),
                Collections.singletonList(new StreamEntity(item)),
                dialog -> dialog.show(
                        fragment.getParentFragmentManager(),
                        "StreamDialogEntry@"
                                + (dialog instanceof PlaylistAppendDialog ? "append" : "create")
                                + "_playlist"
                )
        )
    ),

    SHARE(R.string.share, (fragment, item) ->
            ShareUtils.shareText(fragment.requireContext(), item.getName(), item.getUrl(),
                    item.getThumbnailUrl())),

    DOWNLOAD(R.string.download, (fragment, item) ->
            fetchStreamInfoAndSaveToDatabase(fragment.requireContext(), item.getServiceId(),
                    item.getUrl(), info -> {
                        final DownloadDialog downloadDialog
                                = DownloadDialog.newInstance(fragment.requireContext(), info);
                        downloadDialog.show(fragment.getChildFragmentManager(), "downloadDialog");
                    })
    ),

    OPEN_IN_BROWSER(R.string.open_in_browser, (fragment, item) ->
            ShareUtils.openUrlInBrowser(fragment.requireContext(), item.getUrl())),


    MARK_AS_WATCHED(R.string.mark_as_watched, (fragment, item) ->
        new HistoryRecordManager(fragment.getContext())
                .markAsWatched(item)
                .onErrorComplete()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe()
    ),

    ADD_TO_FILTER_LIST(R.string.add_to_filter_list, (fragment, item) -> {
        final android.content.Context appContext = fragment.requireContext()
                .getApplicationContext();
        // Create confirmation dialog
        new AlertDialog.Builder(fragment.requireContext())
                .setMessage(fragment.getString(R.string.add_to_filter_list_confirm, item.getUploaderName()))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    // User confirmed - execute blocking logic
                    final SharedPreferences pref = PreferenceManager
                            .getDefaultSharedPreferences(appContext);
                    // Get the key from string resources
                    final String channelId = ServiceScopedId.of(item.getServiceId(),
                            item.getUploaderId());
                    final boolean byId = channelId != null;
                    String filterKey = appContext.getString(byId
                            ? R.string.filter_by_channel_id_key
                            : R.string.filter_by_channel_key) + "_set";
                    // Retrieve current filter set or default to empty
                    Set<String> currentFilters = new HashSet<>(pref.getStringSet(filterKey, new HashSet<>()));
                    // Add the new channel to the set
                    currentFilters.add(byId ? channelId : item.getUploaderName());
                    // Save the updated set back to SharedPreferences
                    pref.edit()
                            .putStringSet(filterKey, currentFilters)
                            .apply();
                    ServiceHelper.initServices(appContext);
                    Toast.makeText(
                            appContext, R.string.recaptcha_done_button,
                            Toast.LENGTH_SHORT
                    ).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }),


    SUBSCRIBE_TO_CHANNEL(R.string.subscribe_to_channel, (fragment, item) -> {
        final Context appContext = fragment.requireContext().getApplicationContext();
        final int serviceId = item.getServiceId();
        final java.util.function.Consumer<String> subscribe = channelUrl ->
                ExtractorHelper.getChannelInfo(serviceId, channelUrl, false)
                        .subscribeOn(Schedulers.io())
                        .observeOn(Schedulers.io())
                        .map(info -> {
                            final SubscriptionManager manager = new SubscriptionManager(appContext);
                            if (manager.subscriptionTable()
                                    .getSubscription(info.getServiceId(), info.getUrl())
                                    .blockingGet() != null) {
                                return R.string.already_subscribed;
                            }
                            manager.insertSubscription(SubscriptionEntity.from(info), info);
                            return R.string.subscribed_button_title;
                        })
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(msg -> Toast.makeText(appContext, msg, Toast.LENGTH_SHORT)
                                        .show(),
                                throwable -> ErrorUtil.createNotification(appContext,
                                        new ErrorInfo(throwable, UserAction.SUBSCRIPTION_CHANGE,
                                                "Subscribing: " + channelUrl, serviceId)));
        if (item.getUploaderUrl() != null && !Objects.equals(item.getUploaderUrl(), "")) {
            subscribe.accept(item.getUploaderUrl());
        } else {
            fetchUploaderUrlIfSparse(fragment.requireContext(), serviceId, item.getUrl(),
                    item.getUploaderUrl(), subscribe);
        }
    }),

    DEARROW_EXCLUDE(R.string.dearrow_exclude_entry, (fragment, item) -> {
        final Context context = fragment.requireContext();
        final DeArrowExclusions exclusions = DeArrowSettings.read(context).getExclusions();
        final String videoId = DeArrowVideoId.fromUrl(item.getUrl());
        final boolean[] checked = {
                exclusions.isVideoExcluded(videoId),
                exclusions.isChannelExcluded(item.getUploaderUrl(), item.getUploaderName())};
        new AlertDialog.Builder(context)
                .setTitle(R.string.dearrow_exclude_entry)
                .setMultiChoiceItems(new CharSequence[]{
                        context.getString(R.string.dearrow_exclude_video),
                        item.getUploaderName() == null
                                ? context.getString(R.string.dearrow_exclude_this_channel)
                                : context.getString(R.string.dearrow_exclude_channel,
                                        item.getUploaderName())},
                        checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (videoId != null) {
                        DeArrowExclusions.setVideoExcluded(context, videoId, item.getName(),
                                checked[0]);
                    }
                    DeArrowExclusions.setChannelExcluded(context, item.getUploaderUrl(),
                            item.getUploaderName(), checked[1]);
                    DeArrowExclusions.rebindLists(fragment.getView());
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }),

    NAVIGATE_TO(R.string.navigate_to, (fragment, item) -> {
        throw new UnsupportedOperationException("This needs to be implemented manually "
                + "by using InfoItemDialog.Builder.setAction()");
    }),

    SHOW_STREAM_DETAILS(R.string.show_stream_details, (fragment, item) -> {
        throw new UnsupportedOperationException("This needs to be implemented manually "
                + "by using InfoItemDialog.Builder.setAction()");
    });


    @StringRes
    public final int resource;
    @NonNull
    public final StreamDialogEntry.StreamDialogEntryAction action;

    StreamDialogDefaultEntry(@StringRes final int resource,
                             @NonNull final StreamDialogEntry.StreamDialogEntryAction action) {
        this.resource = resource;
        this.action = action;
    }

    @NonNull
    public StreamDialogEntry toStreamDialogEntry() {
        return new StreamDialogEntry(resource, action);
    }

}
