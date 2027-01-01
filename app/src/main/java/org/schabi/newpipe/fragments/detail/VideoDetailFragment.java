package org.schabi.newpipe.fragments.detail;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.database.ContentObserver;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.RelativeLayout;
import android.widget.LinearLayout;

import android.widget.Toast;
import androidx.annotation.AttrRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.appcompat.widget.Toolbar;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.PreferenceManager;
import androidx.viewpager.widget.ViewPager;

import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.tabs.TabLayout;
import com.squareup.picasso.Callback;

import io.reactivex.rxjava3.core.Single;
import org.schabi.newpipe.App;
import org.schabi.newpipe.R;
import org.schabi.newpipe.database.stream.model.StreamEntity;
import org.schabi.newpipe.databinding.FragmentVideoDetailBinding;
import org.schabi.newpipe.download.DownloadDialog;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.ErrorUtil;
import org.schabi.newpipe.error.ReCaptchaActivity;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockAction;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockCategory;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockExtractorHelper;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockSegment;
import org.schabi.newpipe.extractor.stream.*;
import org.schabi.newpipe.fragments.BackPressable;
import org.schabi.newpipe.fragments.BaseStateFragment;
import org.schabi.newpipe.fragments.EmptyFragment;
import org.schabi.newpipe.fragments.list.comments.CommentReplyFragment;
import org.schabi.newpipe.fragments.list.comments.CommentsFragment;
import org.schabi.newpipe.fragments.list.comments.CommentsFragmentContainer;
import org.schabi.newpipe.fragments.list.sponsorblock.SponsorBlockFragment;
import org.schabi.newpipe.fragments.list.sponsorblock.SponsorBlockFragmentListener;
import org.schabi.newpipe.fragments.list.videos.RelatedItemsFragment;
import org.schabi.newpipe.ktx.AnimationType;
import org.schabi.newpipe.local.dialog.PlaylistDialog;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.cast.CastDialogs;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.PlayerError;
import org.schabi.newpipe.player.VideoDetailPlayerCrasher;
import org.schabi.newpipe.player.PlayerPlaybackState;
import org.schabi.newpipe.player.PlayerPlaybackParameters;
import org.schabi.newpipe.player.RepeatMode;
import org.schabi.newpipe.player.PlaybackStartupTrace;
import org.schabi.newpipe.player.PlayerUiModeController;
import org.schabi.newpipe.player.event.OnKeyDownListener;
import org.schabi.newpipe.player.event.PlayerServiceExtendedEventListener;
import org.schabi.newpipe.player.helper.PlayerHelper;
import org.schabi.newpipe.player.chat.ChatStore;
import org.schabi.newpipe.player.helper.PlayerHolder;
import org.schabi.newpipe.player.mediasession.PlayerServiceInterface;
import org.schabi.newpipe.player.mediaitem.PlayerMediaItem;
import org.schabi.newpipe.player.playqueue.PlayQueue;
import org.schabi.newpipe.player.playqueue.SinglePlayQueue;
import org.schabi.newpipe.sleep.SleepTimerService;
import org.schabi.newpipe.util.*;
import org.schabi.newpipe.util.dearrow.DeArrowBinder;
import org.schabi.newpipe.util.dearrow.DeArrowRow;
import org.schabi.newpipe.util.external_communication.ShareUtils;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

import static android.text.TextUtils.isEmpty;
import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.COMMENTS;
import static org.schabi.newpipe.extractor.StreamingService.ServiceInfo.MediaCapability.SPONSORBLOCK;
import static org.schabi.newpipe.ktx.ViewUtils.animate;
import static org.schabi.newpipe.ktx.ViewUtils.animateRotation;
import static org.schabi.newpipe.player.helper.PlayerHelper.globalScreenOrientationLocked;
import static org.schabi.newpipe.player.playqueue.PlayQueue.RECOVERY_UNSET;
import static org.schabi.newpipe.util.ExtractorHelper.showMetaInfoInTextView;

public final class VideoDetailFragment
        extends BaseStateFragment<StreamInfo>
        implements BackPressable,
        SharedPreferences.OnSharedPreferenceChangeListener,
        View.OnClickListener,
        View.OnLongClickListener,
        PlayerServiceExtendedEventListener,
        OnKeyDownListener,
        SponsorBlockFragmentListener {
    public static final String KEY_SWITCHING_PLAYERS = "switching_players";
    public static final String KEY_FORCE_PLAY_FULLSCREEN = "force_play_fullscreen";

    private static final float MAX_OVERLAY_ALPHA = 0.9f;
    private static final float MAX_PLAYER_HEIGHT = 0.7f;

    public static final String ACTION_SHOW_MAIN_PLAYER =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_SHOW_MAIN_PLAYER";
    public static final String ACTION_HIDE_MAIN_PLAYER =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_HIDE_MAIN_PLAYER";
    public static final String ACTION_PLAYER_STARTED =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_PLAYER_STARTED";
    public static final String ACTION_VIDEO_FRAGMENT_RESUMED =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_VIDEO_FRAGMENT_RESUMED";
    public static final String ACTION_VIDEO_FRAGMENT_STOPPED =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_VIDEO_FRAGMENT_STOPPED";
    public static final String ACTION_VIDEO_ERROR =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_VIDEO_ERROR";
    public static final String ACTION_SEEK_TO =
            App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_SEEK_TO";
    public static final String ACTION_ENTER_FULLSCREEN
            = App.PACKAGE_NAME + ".VideoDetailFragment.ACTION_ENTER_FULLSCREEN";

    private static final String COMMENTS_TAB_TAG = "COMMENTS";
    private static final String RELATED_TAB_TAG = "NEXT VIDEO";
    private static final String DESCRIPTION_TAB_TAG = "DESCRIPTION TAB";
    private static final String SPONSOR_BLOCK_TAB_TAG = "SPONSOR_BLOCK TAB";
    private static final String EMPTY_TAB_TAG = "EMPTY TAB";
    private static final String CHAT_TAB_TAG = "CHAT TAB";
    private static final String VIDEO_TAB_COMMENTS = "comments";
    private static final String VIDEO_TAB_RELATED = "related";
    private static final String VIDEO_TAB_DESCRIPTION = "description";
    private static final String VIDEO_TAB_SPONSORBLOCK = "sponsorblock";
    private static final String VIDEO_TAB_CHAT = "chat";

    private static final String PICASSO_VIDEO_DETAILS_TAG = "PICASSO_VIDEO_DETAILS_TAG";

    // tabs
    private boolean showComments;
    private boolean showRelatedItems;
    private boolean showDescription;
    private boolean showSponsorBlock;
    private String selectedTabTag;
    // true while tabs are changed by code; only user selections update selectedTabTag
    private boolean tabChangeByCode = false;
    @AttrRes
    @NonNull
    final List<Integer> tabIcons = new ArrayList<>();
    @StringRes
    @NonNull
    final List<Integer> tabContentDescriptions = new ArrayList<>();
    private boolean tabSettingsChanged = false;
    private int lastAppBarVerticalOffset = Integer.MAX_VALUE;
    private boolean stickyPlayerEnabled;
    private final Map<View, SavedFocus> blockedFocus = new HashMap<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceChangeListener =
            this::onSharedPreferencesChanged;

    private void onSharedPreferencesChanged(final SharedPreferences sharedPreferences,
                                            final String key) {
        if (getString(R.string.video_tabs_key).equals(key)) {
            final Set<String> videoTabs = getVideoTabs(sharedPreferences);
            showComments = videoTabs.contains(VIDEO_TAB_COMMENTS);
            showRelatedItems = videoTabs.contains(VIDEO_TAB_RELATED);
            showDescription = videoTabs.contains(VIDEO_TAB_DESCRIPTION);
            showSponsorBlock = videoTabs.contains(VIDEO_TAB_SPONSORBLOCK)
                    && sharedPreferences.getBoolean(getString(R.string.sponsor_block_enable_key), true);
            tabSettingsChanged = true;
        } else if (getString(R.string.sponsor_block_enable_key).equals(key)) {
            showSponsorBlock = getVideoTabs(sharedPreferences).contains(VIDEO_TAB_SPONSORBLOCK)
                    && sharedPreferences.getBoolean(key, true);
            tabSettingsChanged = true;
        } else if (getString(R.string.pin_video_to_top_key).equals(key)) {
            updateStickyPlayerMode();
        }
    }

    protected int serviceId = Constants.NO_SERVICE_ID;
    @NonNull
    protected String title = "";
    @Nullable
    protected String url = null;
    @Nullable
    protected PlayQueue playQueue = null;
    int bottomSheetState = BottomSheetBehavior.STATE_EXPANDED;
    protected boolean autoPlayEnabled = true;
    private boolean forceFullscreen = false;

    @Nullable
    private StreamInfo currentInfo = null;
    // URL of the stream the tabs were last successfully built for. TabAdapter silently ignores
    // updates after onSaveInstanceState(), e.g. when the next queued video starts while the app is
    // in background, so the tabs can be stale even though currentInfo and the title are not.
    @Nullable
    private String tabsBuiltForUrl = null;
    private Disposable currentWorker;
    @NonNull
    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable
    private Disposable positionSubscriber = null;
    private Disposable submitSegmentSubscriber;

    private List<VideoStream> sortedVideoStreams;
    private int selectedVideoStreamIndex = -1;
    private long pendingStartupTraceId;
    private BottomSheetBehavior<FrameLayout> bottomSheetBehavior;
    private BroadcastReceiver broadcastReceiver;

    /*//////////////////////////////////////////////////////////////////////////
    // Views
    //////////////////////////////////////////////////////////////////////////*/

    private FragmentVideoDetailBinding binding;

    private TabAdapter pageAdapter;

    private ContentObserver settingsContentObserver;
    @Nullable
    private PlayerServiceInterface playerService;
    private Player player;
    private final PlayerHolder playerHolder = PlayerHolder.getInstance();

    /*//////////////////////////////////////////////////////////////////////////
    // Service management
    //////////////////////////////////////////////////////////////////////////*/
    @Override
    public void onServiceConnected(final Player connectedPlayer,
                                   final PlayerServiceInterface connectedPlayerService,
                                   final boolean playAfterConnect) {
        player = connectedPlayer;
        playerService = connectedPlayerService;
        updateBottomSheetDraggableForFullscreen();

        // It will do nothing if the player is not in fullscreen mode
        hideSystemUiIfNeeded();

        if (!player.videoPlayerSelected() && !playAfterConnect) {
            return;
        }

        if (playerIsNotStopped() && player.videoPlayerSelected()) {
            addVideoPlayerView();
        }

        if (playAfterConnect
                || (currentInfo != null
                && isAutoplayEnabled()
                && player.getParentActivity() == null)) {
            autoPlayEnabled = true; // forcefully start playing
            openVideoPlayerAutoFullscreen();
        }
    }

    @Override
    public void onServiceDisconnected() {
        playerService = null;
        player = null;
        if (binding != null) {
            setPageScrollable(true);
            updateViewPagerVisibility();
            restoreDefaultBrightness();
        }
    }


    /*////////////////////////////////////////////////////////////////////////*/

    public static VideoDetailFragment getInstance(final int serviceId,
                                                  @Nullable final String videoUrl,
                                                  @NonNull final String name,
                                                  @Nullable final PlayQueue queue) {
        final VideoDetailFragment instance = new VideoDetailFragment();
        instance.setInitialData(serviceId, videoUrl, name, queue);
        return instance;
    }

    public static VideoDetailFragment getInstanceInCollapsedState() {
        final VideoDetailFragment instance = new VideoDetailFragment();
        instance.bottomSheetState = BottomSheetBehavior.STATE_COLLAPSED;
        return instance;
    }


    /*//////////////////////////////////////////////////////////////////////////
    // Fragment's Lifecycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        final Set<String> videoTabs = getVideoTabs(prefs);
        showComments = videoTabs.contains(VIDEO_TAB_COMMENTS);
        showRelatedItems = videoTabs.contains(VIDEO_TAB_RELATED);
        showDescription = videoTabs.contains(VIDEO_TAB_DESCRIPTION);
        showSponsorBlock = videoTabs.contains(VIDEO_TAB_SPONSORBLOCK)
                && prefs.getBoolean(getString(R.string.sponsor_block_enable_key), true);
        selectedTabTag = prefs.getString(
                getString(R.string.stream_info_selected_tab_key), COMMENTS_TAB_TAG);
        prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener);

        setupBroadcastReceiver();

        settingsContentObserver = new ContentObserver(new Handler()) {
            @Override
            public void onChange(final boolean selfChange) {
                if (activity != null && !globalScreenOrientationLocked(activity)) {
                    PlayerUiModeController.setOrientation(activity,
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                }
            }
        };
        activity.getContentResolver().registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false,
                settingsContentObserver);
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater, final ViewGroup container,
                             final Bundle savedInstanceState) {
        binding = FragmentVideoDetailBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("serviceId", serviceId);
        outState.putString("title", title);
        outState.putString("url", url);
        outState.putInt("bottomSheetState", sanitizeBottomSheetState(bottomSheetState));
        outState.putBoolean("autoPlayEnabled", autoPlayEnabled);
    }

    @Override
    protected void onRestoreInstanceState(@NonNull final Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        serviceId = savedInstanceState.getInt("serviceId", Constants.NO_SERVICE_ID);
        title = savedInstanceState.getString("title", "");
        url = savedInstanceState.getString("url");
        bottomSheetState = sanitizeBottomSheetState(savedInstanceState.getInt(
                "bottomSheetState", BottomSheetBehavior.STATE_EXPANDED));
        autoPlayEnabled = savedInstanceState.getBoolean("autoPlayEnabled", true);
    }

    @Override
    public void onPause() {
        super.onPause();
        if (currentWorker != null) {
            currentWorker.dispose();
        }
        restoreDefaultBrightness();
        PreferenceManager.getDefaultSharedPreferences(requireContext())
                .edit()
                .putString(getString(R.string.stream_info_selected_tab_key), selectedTabTag)
                .apply();
    }

    @Override
    public void onViewStateRestored(@Nullable final Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        // The setExpanded() done by scrollToTop() only schedules the expand for the next layout,
        // which the configuration change caused by entering fullscreen cancels. The player
        // service keeps isFullscreen, so the fullscreen event is not re-emitted to this new
        // fragment and the restored collapsed offset would leave the player off-screen.
        if (isPlayerAvailable() && player.isFullscreen() && binding != null) {
            binding.appBarLayout.setExpanded(true, false);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        activity.sendBroadcast(new Intent(ACTION_VIDEO_FRAGMENT_RESUMED));

        setupBrightness();

        // Only rebuild the tabs when the tab settings actually changed. Doing it on every resume
        // recreated the related-items (and description) fragments each time, so returning from the
        // share sheet / Home reloaded the related videos. A new video goes through handleResult().
        if (currentInfo != null
                && (tabSettingsChanged || !currentInfo.getUrl().equals(tabsBuiltForUrl))) {
            tabSettingsChanged = false;
            initTabs();
            updateTabs(currentInfo);
        }

        updateStickyPlayerMode();

        // Check if it was loading when the fragment was stopped/paused
        if (wasLoading.getAndSet(false) && !wasCleared()) {
            startLoading(false);
        }
    }

    @Override
    public void onStop() {
        super.onStop();

        if (!activity.isChangingConfigurations()) {
            activity.sendBroadcast(new Intent(ACTION_VIDEO_FRAGMENT_STOPPED));
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();

        // Stop the service when user leaves the app with double back press
        // if video player is selected. Otherwise unbind
        if (activity.isFinishing() && isPlayerAvailable() && player.videoPlayerSelected()) {
            playerHolder.stopService();
        } else {
            playerHolder.setListener(null);
        }

        PreferenceManager.getDefaultSharedPreferences(activity)
                .unregisterOnSharedPreferenceChangeListener(preferenceChangeListener);
        activity.unregisterReceiver(broadcastReceiver);
        activity.getContentResolver().unregisterContentObserver(settingsContentObserver);

        if (positionSubscriber != null) {
            positionSubscriber.dispose();
        }
        if (currentWorker != null) {
            currentWorker.dispose();
        }
        disposables.clear();
        positionSubscriber = null;
        currentWorker = null;

        // sometimes onDestroy is called after initListeners, making the bottomsheet unable to react properly
        // so I have to remove the cleanup
       // bottomSheetBehavior.setBottomSheetCallback(null);

        if (activity.isFinishing()) {
            playQueue = null;
            currentInfo = null;
            stack = new LinkedList<>();
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null;
    }

    @Override
    public void onDetach() {
        super.onDetach();
        if (submitSegmentSubscriber != null) {
            submitSegmentSubscriber.dispose();
        }
    }

    @Override
    public void onActivityResult(final int requestCode, final int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        switch (requestCode) {
            case ReCaptchaActivity.RECAPTCHA_REQUEST:
                if (resultCode == Activity.RESULT_OK) {
                    NavigationHelper.openVideoDetailFragment(requireContext(), getFM(),
                            serviceId, url, title, null, false);
                } else {
                    Log.e(TAG, "ReCaptcha failed");
                }
                break;
            default:
                Log.e(TAG, "Request code from activity not supported [" + requestCode + "]");
                break;
        }
    }

    @Override
    public void onSharedPreferenceChanged(final SharedPreferences sharedPreferences,
                                          final String key) {
        if(key == null){
            return ;
        }
        if (key.equals(getString(R.string.video_tabs_key))) {
            final Set<String> videoTabs = getVideoTabs(sharedPreferences);
            showComments = videoTabs.contains(VIDEO_TAB_COMMENTS);
            showRelatedItems = videoTabs.contains(VIDEO_TAB_RELATED);
            showDescription = videoTabs.contains(VIDEO_TAB_DESCRIPTION);
            showSponsorBlock = videoTabs.contains(VIDEO_TAB_SPONSORBLOCK)
                    && sharedPreferences.getBoolean(getString(R.string.sponsor_block_enable_key), true);
            tabSettingsChanged = true;
        } else if (key.equals(getString(R.string.sponsor_block_enable_key))) {
            showSponsorBlock = getVideoTabs(sharedPreferences).contains(VIDEO_TAB_SPONSORBLOCK)
                    && sharedPreferences.getBoolean(key, true);
            tabSettingsChanged = true;
        } else if (key.equals(getString(R.string.pin_video_to_top_key))) {
            updateStickyPlayerMode();
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // OnClick
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onClick(final View v) {
        final int id = v.getId();
        if (id == R.id.detail_controls_background) {
            replaceQueueIfUserConfirms(playQueue, this::openBackgroundPlayer);
        } else if (id == R.id.detail_controls_popup) {
            replaceQueueIfUserConfirms(playQueue, this::openPopupPlayer);
        } else if (id == R.id.detail_controls_playlist_append) {
            if (getFM() != null && currentInfo != null) {
                disposables.add(
                        PlaylistDialog.createCorrespondingDialog(
                                getContext(),
                                Collections.singletonList(new StreamEntity(currentInfo)),
                                dialog -> dialog.show(getFM(), TAG)
                        )
                );
            }
        } else if (id == R.id.detail_controls_download) {
            if (PermissionHelper.checkStoragePermissions(activity,
                    PermissionHelper.DOWNLOAD_DIALOG_REQUEST_CODE)) {
                this.openDownloadDialog();
            }
        } else if (id == R.id.detail_controls_share) {
            if (currentInfo != null) {
                ShareUtils.shareText(requireContext(), currentInfo.getName(),
                        currentInfo.getUrl(), currentInfo.getThumbnailUrl());
            }
        } else if (id == R.id.detail_controls_open_in_browser) {
            if (currentInfo != null) {
                ShareUtils.openUrlInBrowser(requireContext(), currentInfo.getUrl());
            }
        } else if (id == R.id.detail_controls_start_sleep_timer) {
            if (currentInfo != null) {
                Intent serviceIntent = new Intent(requireContext(), SleepTimerService.class);
                serviceIntent.setAction(SleepTimerService.ACTION_START_TIMER);
                // get time from shared preferences
                int time = Integer.parseInt(PreferenceManager.getDefaultSharedPreferences(activity).getString(
                        getString(R.string.sleep_timer_length_key), String.valueOf(15)
                ));
                serviceIntent.putExtra("timeInMillis", time * 60000); // 60 seconds
                activity.startService(serviceIntent);
            }
        } else if (id == R.id.detail_controls_cast_pipepipe) {
            if (currentInfo != null) {
                final Player holderPlayer = PlayerHolder.getInstance().getPlayer();
                final boolean sameStream = holderPlayer != null
                        && holderPlayer.getCurrentStreamInfo()
                                .map(i -> currentInfo.getUrl().equals(i.getUrl())).orElse(false);
                CastDialogs.INSTANCE.showPicker(activity, currentInfo.getServiceId(),
                        currentInfo.getUrl(), sameStream ? holderPlayer.getCurrentPosition() : 0);
            }
        } else if (id == R.id.detail_uploader_root_layout) {
            if (isEmpty(currentInfo.getSubChannelUrl())) {
                if (!isEmpty(currentInfo.getUploaderUrl())) {
                    openChannel(currentInfo.getUploaderUrl(), currentInfo.getUploaderName());
                }

                if (DEBUG) {
                    Log.i(TAG, "Can't open sub-channel because we got no channel URL");
                }
            } else {
                openChannel(currentInfo.getSubChannelUrl(),
                        currentInfo.getSubChannelName());
            }
        } else if (id == R.id.detail_thumbnail_root_layout) {
            replaceQueueIfUserConfirms(playQueue, () -> {
                if (currentInfo != null) {
                    pendingStartupTraceId = PlaybackStartupTrace.begin(
                            currentInfo.getId(), currentInfo.getUrl());
                }
                autoPlayEnabled = true; // forcefully start playing
                // FIXME Workaround #7427
                if (isPlayerAvailable()) {
                    player.setRecovery();
                }
                openVideoPlayerAutoFullscreen();
            });
        } else if (id == R.id.detail_video_title_view
                || id == R.id.detail_title_root_layout
                || id == R.id.detail_toggle_secondary_controls_view) {
            toggleTitleAndSecondaryControls();
        } else if (id == R.id.overlay_thumbnail || id == R.id.overlay_metadata_layout || id == R.id.overlay_buttons_layout) {
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        } else if (id == R.id.overlay_play_pause_button) {
            if (playerIsNotStopped()) {
                player.playPause();
                player.hideControls(0, 0);
                showSystemUi();
            } else {
                if (currentInfo != null) {
                    pendingStartupTraceId = PlaybackStartupTrace.begin(
                            currentInfo.getId(), currentInfo.getUrl());
                }
                autoPlayEnabled = true; // forcefully start playing
                openVideoPlayer(false);
            }

            setOverlayPlayPauseImage(isPlayerAvailable() && player.isPlaying());
        } else if (id == R.id.overlay_close_button) {
            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_HIDDEN);
        } else if (id == R.id.overlay_play_queue_button) {
            if (isPlayerAvailable()) {
                Intent queueActivityIntent = NavigationHelper.getPlayQueueActivityIntent(activity);
                activity.startActivity(queueActivityIntent);
            }
        }
    }

    private void openChannel(final String subChannelUrl, final String subChannelName) {
        try {
            NavigationHelper.openChannelFragment(getFM(), currentInfo.getServiceId(),
                    subChannelUrl, subChannelName);
        } catch (final Exception e) {
            ErrorUtil.showUiErrorSnackbar(this, "Opening channel fragment", e);
        }
    }

    @Override
    public boolean onLongClick(final View v) {
        if (isLoading.get() || currentInfo == null) {
            return false;
        }

        final int id = v.getId();
        if (id == R.id.detail_controls_download) {
            NavigationHelper.openDownloads(activity);
        } else if (id == R.id.overlay_thumbnail || id == R.id.overlay_metadata_layout) {
            openChannel(currentInfo.getUploaderUrl(), currentInfo.getUploaderName());
        } else if (id == R.id.detail_uploader_root_layout) {
            if (isEmpty(currentInfo.getSubChannelUrl())) {
                Log.w(TAG,
                        "Can't open parent channel because we got no parent channel URL");
            } else {
                openChannel(currentInfo.getUploaderUrl(), currentInfo.getUploaderName());
            }
        } else if (id == R.id.detail_video_title_view || id == R.id.detail_title_root_layout) {
            ShareUtils.copyToClipboard(requireContext(),
                    binding.detailVideoTitleView.getText().toString());
        } else if (id == R.id.detail_toggle_secondary_controls_view) {
            hideTitleAndSecondaryControls();
        } else if (id == R.id.detail_controls_playlist_append) {
            if (getFM() != null && currentInfo != null) {
                disposables.add(
                        PlaylistDialog.createCorrespondingDialog(
                                getContext(),
                                currentInfo.getRelatedItems().stream()
                                        .filter(x -> x instanceof StreamInfoItem)
                                        .filter(x -> ((StreamInfoItem) x).getUploaderName() != null)
                                        .map(x -> new StreamEntity((StreamInfoItem)x))
                                        .collect(Collectors.toList()),
                                dialog -> dialog.show(getFM(), TAG)
                        )
                );
            }
        }

        return true;
    }

    private void toggleTitleAndSecondaryControls() {
        if (binding.detailSecondaryControlPanel.getVisibility() == View.GONE) {
            binding.detailVideoTitleView.setMaxLines(10);
            animateRotation(binding.detailToggleSecondaryControlsView,
                    Player.DEFAULT_CONTROLS_DURATION, 180);
            binding.detailSecondaryControlPanel.setVisibility(View.VISIBLE);
        } else {
            binding.detailVideoTitleView.setMaxLines(1);
            animateRotation(binding.detailToggleSecondaryControlsView,
                    Player.DEFAULT_CONTROLS_DURATION, 0);
            binding.detailSecondaryControlPanel.setVisibility(View.GONE);
        }
        // view pager height has changed, update the tab layout
        updateTabLayoutVisibility();
    }

    private void hideTitleAndSecondaryControls() {
        if (binding.detailContentRootHiding.getVisibility() == View.GONE) {
            binding.detailVideoTitleView.setMaxLines(10);
            animateRotation(binding.detailToggleSecondaryControlsView,
                    Player.DEFAULT_CONTROLS_DURATION, 180);
            binding.detailContentRootHiding.setVisibility(View.VISIBLE);
        } else {
            binding.detailVideoTitleView.setMaxLines(1);
            binding.detailContentRootHiding.setVisibility(View.GONE);
        }
        // view pager height has changed, update the tab layout
        updateTabLayoutVisibility();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Init
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onViewCreated(@NonNull final View rootView, final Bundle savedInstanceState) {
        super.onViewCreated(rootView, savedInstanceState);
    }

    @Override // called from onViewCreated in {@link BaseFragment#onViewCreated}
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);

        pageAdapter = new TabAdapter(getChildFragmentManager());
        binding.viewPager.setAdapter(pageAdapter);
        binding.tabLayout.setupWithViewPager(binding.viewPager);
        binding.viewPager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(final int position) {
                final String tag = pageAdapter.getItemTitle(position);
                if (!tabChangeByCode && tag != null && !EMPTY_TAB_TAG.equals(tag)) {
                    selectedTabTag = tag;
                }
            }
        });
        ChatStore.INSTANCE.getAvailable().observe(getViewLifecycleOwner(), v -> syncChatTab());
        updateStickyPlayerMode();

        binding.detailThumbnailRootLayout.requestFocus();

        binding.detailControlsCastPipepipe.setVisibility(
                DeviceUtils.isTv(requireContext()) ? View.GONE : View.VISIBLE);
        binding.detailControlsCrashThePlayer.setVisibility(
                DEBUG && PreferenceManager.getDefaultSharedPreferences(getContext())
                        .getBoolean(getString(R.string.show_crash_the_player_key), false)
                        ? View.VISIBLE
                        : View.GONE
        );

        if (DeviceUtils.isTv(getContext())) {
            // remove ripple effects from detail controls
            final int transparent = ContextCompat.getColor(requireContext(),
                    R.color.transparent_background_color);
            binding.detailControlsPlaylistAppend.setBackgroundColor(transparent);
            binding.detailControlsBackground.setBackgroundColor(transparent);
            binding.detailControlsPopup.setBackgroundColor(transparent);
            binding.detailControlsDownload.setBackgroundColor(transparent);
            binding.detailControlsShare.setBackgroundColor(transparent);
            binding.detailControlsOpenInBrowser.setBackgroundColor(transparent);
        }
    }

    @Override
    protected void initListeners() {
        super.initListeners();

        binding.detailTitleRootLayout.setOnClickListener(this);
        binding.detailTitleRootLayout.setOnLongClickListener(this);
        binding.detailToggleSecondaryControlsView.setOnClickListener(this);
        binding.detailToggleSecondaryControlsView.setOnLongClickListener(this);
        binding.detailUploaderRootLayout.setOnClickListener(this);
        binding.detailUploaderRootLayout.setOnLongClickListener(this);
        binding.detailThumbnailRootLayout.setOnClickListener(this);

        binding.detailControlsBackground.setOnClickListener(this);
        binding.detailControlsPopup.setOnClickListener(this);
        binding.detailControlsPlaylistAppend.setOnClickListener(this);
        binding.detailControlsPlaylistAppend.setOnLongClickListener(this);
        binding.detailControlsDownload.setOnClickListener(this);
        binding.detailControlsDownload.setOnLongClickListener(this);
        binding.detailControlsShare.setOnClickListener(this);
        binding.detailControlsOpenInBrowser.setOnClickListener(this);
        binding.detailControlsStartSleepTimer.setOnClickListener(this);
        binding.detailControlsCastPipepipe.setOnClickListener(this);
        if (DEBUG) {
            binding.detailControlsCrashThePlayer.setOnClickListener(
                    v -> VideoDetailPlayerCrasher.onCrashThePlayer(
                            this.getContext(),
                            this.player,
                            getLayoutInflater())
            );
        }

        binding.overlayThumbnail.setOnClickListener(this);
        binding.overlayThumbnail.setOnLongClickListener(this);
        binding.overlayMetadataLayout.setOnClickListener(this);
        binding.overlayMetadataLayout.setOnLongClickListener(this);
        binding.overlayButtonsLayout.setOnClickListener(this);
        binding.overlayCloseButton.setOnClickListener(this);
        binding.overlayPlayPauseButton.setOnClickListener(this);
        binding.overlayPlayQueueButton.setOnClickListener(this);

        binding.detailControlsBackground.setOnTouchListener(getOnControlsTouchListener());
        binding.detailControlsPopup.setOnTouchListener(getOnControlsTouchListener());

        binding.appBarLayout.addOnOffsetChangedListener((layout, verticalOffset) -> {
            // prevent useless updates to tab layout visibility if nothing changed
            if (verticalOffset != lastAppBarVerticalOffset) {
                lastAppBarVerticalOffset = verticalOffset;
                // the view was scrolled
                updateTabLayoutVisibility();
            }
        });

        setupBottomPlayer();
        if (!playerHolder.isBound()) {
            setHeightThumbnail();
        } else {
            playerHolder.startService(false, this);
        }
    }

    private View.OnTouchListener getOnControlsTouchListener() {
        return (view, motionEvent) -> {
//            if (!PreferenceManager.getDefaultSharedPreferences(activity)
//                    .getBoolean(getString(R.string.show_hold_to_append_key), true)) {
//                return false;
//            }
//
//            if (motionEvent.getAction() == MotionEvent.ACTION_DOWN) {
//                animate(binding.touchAppendDetail, true, 250, AnimationType.ALPHA,
//                        0, () ->
//                                animate(binding.touchAppendDetail, false, 1500,
//                                        AnimationType.ALPHA, 1000));
//            }
            return false;
        };
    }

    private void initThumbnailViews(@NonNull final StreamInfo info) {
        PicassoHelper.loadScaledDownThumbnail(getContext(), info.getThumbnailUrl()).tag(PICASSO_VIDEO_DETAILS_TAG)
                .into(binding.detailThumbnailImageView, new Callback() {
                    @Override
                    public void onSuccess() {
                        // nothing to do, the image was loaded correctly into the thumbnail
                    }

                    @Override
                    public void onError(final Exception e) {
                        showSnackBarError(new ErrorInfo(e, UserAction.LOAD_IMAGE,
                                info.getThumbnailUrl(), info).asWarning());
                    }
                });

        PicassoHelper.loadAvatar(info.getSubChannelAvatarUrl()).tag(PICASSO_VIDEO_DETAILS_TAG)
                .into(binding.detailSubChannelThumbnailView);
        PicassoHelper.loadAvatar(info.getUploaderAvatarUrl()).tag(PICASSO_VIDEO_DETAILS_TAG)
                .into(binding.detailUploaderThumbnailView);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // OwnStack
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * Stack that contains the "navigation history".<br>
     * The peek is the current video.
     */
    private static LinkedList<StackItem> stack = new LinkedList<>();

    @Override
    public boolean onKeyDown(final int keyCode) {
        return isPlayerAvailable() && player.onKeyDown(keyCode);
    }

    @Override
    public boolean onBackPressed() {
        if (DEBUG) {
            Log.d(TAG, "onBackPressed() called");
        }

        if (callCommentFragmentOnBack()) {
            return true;
        }

        // If we are in fullscreen mode just exit from it via first back press
        if (isPlayerAvailable() && player.isFullscreen()) {
            if (!DeviceUtils.isTablet(activity)) {
                player.pause();
            }
            player.changeFullscreen(false);
            setAutoPlay(false);
            return true;
        }

        // If we have something in history of played items we replay it here
        if (isPlayerAvailable()
                && player.getPlayQueue() != null
                && player.videoPlayerSelected()
                && player.getPlayQueue().previous()) {
            return true; // no code here, as previous() was used in the if
        }

        // That means that we are on the start of the stack,
        if (stack.size() <= 1) {
            PlayerUiModeController.setOrientation(activity,
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            return false; // let MainActivity handle the onBack (e.g. to minimize the mini player)
        }

        // Remove top
        stack.pop();
        // Get stack item from the new top
        setupFromHistoryItem(Objects.requireNonNull(stack.peek()));

        return true;
    }

    private boolean callCommentFragmentOnBack() {
        final int currentItem = binding.viewPager.getCurrentItem();
        final String currentPage = pageAdapter.getItemTitle(currentItem);
        if (COMMENTS_TAB_TAG.equals(currentPage)) {
            // Delegate to the comments tab itself: it owns the replies in its child FragmentManager
            // and pops them on back. (Previously this popped the parent FM directly, which could
            // recreate a comment fragment in a destroyed container -> crash when going to pop-up.)
            final Fragment tab = pageAdapter.getItem(currentItem);
            if (tab instanceof BackPressable) {
                return ((BackPressable) tab).onBackPressed();
            }
        }
        return false;
    }

    private void setupFromHistoryItem(final StackItem item) {
        setAutoPlay(false);
        hideMainPlayerOnLoadingNewStream();

        setInitialData(item.getServiceId(), item.getUrl(),
                item.getTitle() == null ? "" : item.getTitle(), item.getPlayQueue());
        startLoading(false);

        // Maybe an item was deleted in background activity
        if (item.getPlayQueue().getItem() == null) {
            return;
        }

        final PlayerMediaItem playQueueItem = item.getPlayQueue().getItem();
        // Update title, url, uploader from the last item in the stack (it's current now)
        final boolean isPlayerStopped = !isPlayerAvailable() || player.isStopped();
        if (playQueueItem != null && isPlayerStopped) {
            updateOverlayData(playQueueItem.getTitle(),
                    playQueueItem.getUploader(), playQueueItem.getThumbnailUrl());
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Info loading and handling
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    protected void doInitialLoadLogic() {
        if (wasCleared()) {
            return;
        }

        if (currentInfo == null) {
            prepareAndLoadInfo();
        } else {
            prepareAndHandleInfoIfNeededAfterDelay(currentInfo, false, 50);
        }
    }

    public void selectAndLoadVideo(final int newServiceId,
                                   @Nullable final String newUrl,
                                   @NonNull final String newTitle,
                                   @Nullable final PlayQueue newQueue) {
        if (isPlayerAvailable() && newQueue != null && playQueue != null
                && playQueue.getItem() != null && !playQueue.getItem().getUrl().equals(newUrl)) {
            // Preloading can be disabled since playback is surely being replaced.
            player.disablePreloadingOfCurrentTrack();
        }

        setInitialData(newServiceId, newUrl, newTitle, newQueue);
        startLoading(false, true);
    }

    private void prepareAndHandleInfoIfNeededAfterDelay(final StreamInfo info,
                                                        final boolean scrollToTop,
                                                        final long delay) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (activity == null) {
                return;
            }
            // Data can already be drawn, don't spend time twice. The displayed title is not
            // always info.getName(): DeArrow may have replaced it, and treating that as "not
            // drawn yet" would redraw the whole page on every check. The title alone is not
            // enough though: titles can repeat across videos, and the title may be updated while
            // the tabs failed to, so the tabs must also belong to this stream.
            final String shown = binding.detailVideoTitleView.getText().toString();
            if ((info.getName().equals(shown)
                    || DeArrowBinder.isShowingTitle(activity, info, shown))
                    && info.getUrl().equals(tabsBuiltForUrl)) {
                return;
            }
            prepareAndHandleInfo(info, scrollToTop);
        }, delay);
    }

    private void prepareAndHandleInfo(final StreamInfo info, final boolean scrollToTop) {
        if (DEBUG) {
            Log.d(TAG, "prepareAndHandleInfo() called with: "
                    + "info = [" + info + "], scrollToTop = [" + scrollToTop + "]");
        }

        showLoading();
        initTabs();

        if (scrollToTop) {
            scrollToTop();
        }
        handleResult(info);
        showContent();

    }

    protected void prepareAndLoadInfo() {
        scrollToTop();
        startLoading(false);
    }

    @Override
    public void startLoading(final boolean forceLoad) {
        super.startLoading(forceLoad);

        initTabs();
        currentInfo = null;
        if (currentWorker != null) {
            currentWorker.dispose();
        }

        runWorker(forceLoad, stack.isEmpty());
    }

    private void startLoading(final boolean forceLoad, final boolean addToBackStack) {
        super.startLoading(forceLoad);

        initTabs();
        currentInfo = null;
        if (currentWorker != null) {
            currentWorker.dispose();
        }

        runWorker(forceLoad, addToBackStack);
    }

    private void runWorker(final boolean forceLoad, final boolean addToBackStack) {
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        currentWorker = ExtractorHelper.getStreamInfo(serviceId, url, forceLoad
                        || url.contains("live.bilibili.com"))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    isLoading.set(false);
                    hideMainPlayerOnLoadingNewStream();
                    handleResult(result);
                    showContent();
                    if (addToBackStack) {
                        if (playQueue == null) {
                            playQueue = new SinglePlayQueue(result);
                        }
                        if (stack.isEmpty() || !stack.peek().getPlayQueue().equals(playQueue)) {
                            stack.push(new StackItem(serviceId, url, title, playQueue));
                        }
                    }

                    if (isAutoplayEnabled()) {
                        openVideoPlayerAutoFullscreen();
                    }
                }, throwable -> showError(new ErrorInfo(throwable, UserAction.REQUESTED_STREAM,
                        url == null ? "no url" : url, serviceId)));
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Tabs
    //////////////////////////////////////////////////////////////////////////*/

    private void initTabs() {
        tabsBuiltForUrl = null;
        markTabChangeByCode();
        pageAdapter.clearAllItems();
        tabIcons.clear();
        tabContentDescriptions.clear();

        if (shouldShowComments()) {
            try {
                pageAdapter.addFragment(
                        EmptyFragment.newInstance(false), COMMENTS_TAB_TAG);
                tabIcons.add(R.drawable.ic_comment);
                tabContentDescriptions.add(R.string.comments_tab_description);
            } catch (final Exception e) {
                if (DEBUG) {
                    Log.e(TAG, "initTabs() error adding comments tab", e);
                }
            }
        }

        if (showRelatedItems && binding.relatedItemsLayout == null) {
            // temp empty fragment. will be updated in handleResult
            try {
                pageAdapter.addFragment(EmptyFragment.newInstance(false), RELATED_TAB_TAG);
                tabIcons.add(R.drawable.ic_art_track);
                tabContentDescriptions.add(R.string.related_items_tab_description);
            } catch (IllegalStateException e) {
                // Fragment already added
                Log.e(TAG, "initTabs() error adding related tab", e);
            }
        }

        if (showDescription) {
            // temp empty fragment. will be updated in handleResult
            try {
                pageAdapter.addFragment(EmptyFragment.newInstance(false), DESCRIPTION_TAB_TAG);
                tabIcons.add(R.drawable.ic_description);
                tabContentDescriptions.add(R.string.description_tab_description);
            } catch (IllegalStateException e) {
                // Fragment already added
                Log.e(TAG, "initTabs() error adding description tab", e);
            }
        }
        if (shouldShowSponsorBlock()) {
            // temp empty fragment. will be updated in handleResult
            pageAdapter.addFragment(EmptyFragment.newInstance(false), SPONSOR_BLOCK_TAB_TAG);
            tabIcons.add(R.drawable.ic_sponsor_block_enable);
            tabContentDescriptions.add(R.string.sponsor_block);
        }

        if (pageAdapter.getCount() == 0) {
            pageAdapter.addFragment(EmptyFragment.newInstance(true), EMPTY_TAB_TAG);
        }
        pageAdapter.notifyDataSetUpdate();
        syncChatTab();

        if (pageAdapter.getCount() >= 2) {
            final int position = pageAdapter.getItemPositionByTitle(selectedTabTag);
            if (position != -1) {
                binding.viewPager.setCurrentItem(position, false);
            }
            updateTabIconsAndContentDescriptions();
        }
        // the page adapter now contains tabs: show the tab layout
        updateTabLayoutVisibility();
    }

    /**
     * To be called whenever {@link #pageAdapter} is modified, since that triggers a refresh in
     * {@link FragmentVideoDetailBinding#tabLayout} resetting all tab's icons and content
     * descriptions. This reads icons from {@link #tabIcons} and content descriptions from
     * {@link #tabContentDescriptions}, which are all set in {@link #initTabs()}.
     */
    private void updateTabIconsAndContentDescriptions() {
        for (int i = 0; i < tabIcons.size(); ++i) {
            final TabLayout.Tab tab = binding.tabLayout.getTabAt(i);
            if (tab != null) {
                tab.setIcon(tabIcons.get(i));
                tab.setContentDescription(tabContentDescriptions.get(i));
            }
        }
    }

    private void updateTabs(@NonNull final StreamInfo info) {
        // TabAdapter ignores every change once the state is saved; retry in onResume()
        tabsBuiltForUrl = getChildFragmentManager().isStateSaved() ? null : info.getUrl();
        if (info.isRoundPlayStream() || (showRelatedItems && info.isSupportRelatedItems())) {
            try {
                if (binding.relatedItemsLayout == null) { // phone
                    pageAdapter.updateItem(RELATED_TAB_TAG, RelatedItemsFragment.getInstance(info));
                } else { // tablet + TV
                    getChildFragmentManager().beginTransaction()
                            .replace(R.id.relatedItemsLayout, RelatedItemsFragment.getInstance(info))
                            .commitAllowingStateLoss();
                    binding.relatedItemsLayout.setVisibility(
                            isPlayerAvailable() && player.isFullscreen() ? View.GONE : View.VISIBLE);
                }
            } catch (IllegalStateException e) {
                // Fragment already added
                Log.e(TAG, "updateTabs() error updating related tab", e);
            }
        }
        if (!info.isSupportRelatedItems()){
            int index = pageAdapter.getItemPositionByTitle(RELATED_TAB_TAG);
            if(index != -1){
                pageAdapter.removeItem(index);
                tabIcons.remove(Integer.valueOf(R.drawable.ic_art_track));
                tabContentDescriptions.remove(Integer.valueOf(R.string.related_items_tab_description));
            }
        }

        if(!info.isSupportComments() || !shouldShowComments()){
            int index = pageAdapter.getItemPositionByTitle(COMMENTS_TAB_TAG);
            if(index != -1){
                pageAdapter.removeItem(index);
                tabIcons.remove(Integer.valueOf(R.drawable.ic_comment));
                tabContentDescriptions.remove(Integer.valueOf(R.string.comments_tab_description));
            }
        } else{
            int index = pageAdapter.getItemPositionByTitle(COMMENTS_TAB_TAG);
            if (index == -1 || !(pageAdapter.getItem(index) instanceof CommentsFragmentContainer)) {
                pageAdapter.updateItem(COMMENTS_TAB_TAG, CommentsFragmentContainer.getInstance(serviceId, url, title));
            } else {
                Fragment existing = pageAdapter.getItem(index);
                ((CommentsFragmentContainer) existing).update(serviceId, url, title);
            }
        }

        if (showDescription) {
            pageAdapter.updateItem(DESCRIPTION_TAB_TAG, new DescriptionFragment(info));
        }

        if (shouldShowSponsorBlock()) {
            final boolean isLiveStream = info.getStreamType() == StreamType.LIVE_STREAM;
            if (isLiveStream) {
                // exclude for live streams
                int index = pageAdapter.getItemPositionByTitle(SPONSOR_BLOCK_TAB_TAG);
                if(index != -1){
                    pageAdapter.removeItem(index);
                    tabIcons.remove(Integer.valueOf(R.drawable.ic_sponsor_block_enable));
                    tabContentDescriptions.remove(Integer.valueOf(R.string.sponsor_block));
                }
            } else {
                final SponsorBlockFragment sponsorBlockFragment = new SponsorBlockFragment(info);
                sponsorBlockFragment.setListener(this);

                pageAdapter.updateItem(SPONSOR_BLOCK_TAB_TAG, sponsorBlockFragment);

                sponsorBlockFragment.setSponsorBlockMode(
                        SponsorBlockHelper.getSkippingMode(requireContext()));
            }
        }

        updateViewPagerVisibility();
        pageAdapter.notifyDataSetUpdate();
        updateTabIconsAndContentDescriptions();
        syncChatTab();
    }

    private boolean shouldShowChat() {
        if (currentInfo == null || !currentInfo.isSupportBulletComments()) {
            return false;
        }
        try {
            if (!NewPipe.getService(serviceId).getServiceInfo().getMediaCapabilities()
                    .contains(StreamingService.ServiceInfo.MediaCapability.BULLET_COMMENTS)) {
                return false;
            }
        } catch (final ExtractionException e) {
            return false;
        }
        // loading the chat found nothing for this stream
        if (Boolean.FALSE.equals(ChatStore.INSTANCE.getAvailable().getValue())) {
            return false;
        }
        final SharedPreferences prefs =
                PreferenceManager.getDefaultSharedPreferences(requireContext());
        // the video tabs option only controls whether the tab is added, fullscreen chat is unaffected
        return getVideoTabs(prefs).contains(VIDEO_TAB_CHAT)
                && prefs.getBoolean(getString(R.string.bullet_comments_chat_mode_key), true);
    }

    /** Ignores page changes caused by tab rebuilds until the pager has laid out again. */
    private void markTabChangeByCode() {
        tabChangeByCode = true;
        binding.viewPager.post(() -> tabChangeByCode = false);
    }

    /** Makes the presence of the chat tab match whether the current stream has a chat. */
    private void syncChatTab() {
        if (binding == null || pageAdapter == null || !isAdded()) {
            return;
        }
        final boolean want = shouldShowChat();
        markTabChangeByCode();
        final int index = pageAdapter.getItemPositionByTitle(CHAT_TAB_TAG);
        final String currentTag = pageAdapter.getCount() == 0 ? null
                : pageAdapter.getItemTitle(binding.viewPager.getCurrentItem());
        if (want && index == -1) {
            final int emptyIndex = pageAdapter.getItemPositionByTitle(EMPTY_TAB_TAG);
            if (emptyIndex != -1) {
                pageAdapter.removeItem(emptyIndex);
            }
            pageAdapter.addFragment(new ChatFragment(), CHAT_TAB_TAG, 0);
            tabIcons.add(0, R.drawable.ic_bullet_comment_enabled);
            tabContentDescriptions.add(0, R.string.chat_tab_description);
        } else if (!want && index != -1) {
            pageAdapter.removeItem(index);
            if (index < tabIcons.size()) {
                tabIcons.remove(index);
                tabContentDescriptions.remove(index);
            }
            if (pageAdapter.getCount() == 0) {
                pageAdapter.addFragment(EmptyFragment.newInstance(true), EMPTY_TAB_TAG);
            }
        } else {
            return;
        }
        pageAdapter.notifyDataSetUpdate();
        final int chatIndex = pageAdapter.getItemPositionByTitle(CHAT_TAB_TAG);
        if (want && CHAT_TAB_TAG.equals(selectedTabTag) && chatIndex != -1) {
            binding.viewPager.setCurrentItem(chatIndex, false);
        } else if (currentTag != null) {
            final int keep = pageAdapter.getItemPositionByTitle(currentTag);
            if (keep != -1 && keep != binding.viewPager.getCurrentItem()) {
                binding.viewPager.setCurrentItem(keep, false);
            }
        }
        updateTabIconsAndContentDescriptions();
        updateTabLayoutVisibility();
    }

    private boolean shouldShowComments() {
        try {
            return showComments && NewPipe.getService(serviceId)
                    .getServiceInfo()
                    .getMediaCapabilities()
                    .contains(COMMENTS);
        } catch (final ExtractionException e) {
            return false;
        }
    }

    private boolean shouldShowSponsorBlock() {
        try {
            return showSponsorBlock && NewPipe.getService(serviceId)
                    .getServiceInfo()
                    .getMediaCapabilities()
                    .contains(SPONSORBLOCK);
        } catch (final ExtractionException e) {
            return false;
        }
    }

    private Set<String> getVideoTabs(final SharedPreferences sharedPreferences) {
        return sharedPreferences.getStringSet(getString(R.string.video_tabs_key),
                new HashSet<>(Arrays.asList(
                        VIDEO_TAB_COMMENTS,
                        VIDEO_TAB_RELATED,
                        VIDEO_TAB_SPONSORBLOCK,
                        VIDEO_TAB_DESCRIPTION,
                        VIDEO_TAB_CHAT
                )));
    }

    private void updateViewPagerVisibility() {
        // The locked fullscreen app bar is taller than the screen. Measuring the pager below it
        // would wrap a negative height into a huge viewport and load every page of comments.
        final boolean fullscreen = isPlayerAvailable() && player.isFullscreen();
        final boolean visible = !fullscreen && currentInfo != null && lastPanelError == null;
        binding.viewPager.setVisibility(visible ? View.VISIBLE : View.GONE);
        updateTabLayoutVisibility();
    }

    public void updateTabLayoutVisibility() {

        if (binding == null) {
            //If binding is null we do not need to and should not do anything with its object(s)
            return;
        }

        if (pageAdapter.getCount() < 2 || binding.viewPager.getVisibility() != View.VISIBLE) {
            // hide tab layout if there is only one tab or if the view pager is also hidden
            binding.tabLayout.setVisibility(View.GONE);
        } else {
            // call `post()` to be sure `viewPager.getHitRect()`
            // is up to date and not being currently recomputed
            binding.tabLayout.post(() -> {
                if (getContext() != null && binding != null
                        && binding.viewPager.getVisibility() == View.VISIBLE) {
                    final Rect pagerHitRect = new Rect();
                    binding.viewPager.getHitRect(pagerHitRect);

                    final Point displaySize = new Point();
                    Objects.requireNonNull(ContextCompat.getSystemService(getContext(),
                            WindowManager.class)).getDefaultDisplay().getSize(displaySize);

                    final int viewPagerVisibleHeight = displaySize.y - pagerHitRect.top;
                    // see TabLayout.DEFAULT_HEIGHT, which is equal to 48dp
                    final float tabLayoutHeight = TypedValue.applyDimension(
                            TypedValue.COMPLEX_UNIT_DIP, 48, getResources().getDisplayMetrics());

                    if (viewPagerVisibleHeight > tabLayoutHeight * 2) {
                        // no translation at all when viewPagerVisibleHeight > tabLayout.height * 3
                        binding.tabLayout.setTranslationY(
                                Math.max(0, tabLayoutHeight * 3 - viewPagerVisibleHeight));
                        binding.tabLayout.setVisibility(View.VISIBLE);
                    } else {
                        // view pager is not visible enough
                        binding.tabLayout.setVisibility(View.GONE);
                    }
                }
            });
        }
    }

    public void scrollToTop() {
        binding.appBarLayout.setExpanded(true, true);
        // notify tab layout of scrolling
        updateTabLayoutVisibility();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Play Utils
    //////////////////////////////////////////////////////////////////////////*/

    private void openBackgroundPlayer() {

        final boolean useExternalAudioPlayer = false;

        if (isPlayerAvailable()) {
            player.changeFullscreen(false);
        }

        if (isPlayerAvailable()) {
            // FIXME Workaround #7427
            player.setRecovery();
        }

        if (!useExternalAudioPlayer) {
            openNormalBackgroundPlayer();
        } else {
            final AudioStream audioStream = currentInfo.getAudioStreams()
                    .get(AudioStreamSelector.getDefaultAudioFormat(activity, currentInfo.getAudioStreams()));
            startOnExternalPlayer(activity, currentInfo, audioStream);
        }
    }

    private void openPopupPlayer() {
        if (!PermissionHelper.isPopupEnabled(activity)) {
            PermissionHelper.showPopupEnablementToast(activity);
            return;
        }

        // See UI changes while remote playQueue changes
        if (!isPlayerAvailable()) {
            playerHolder.startService(false, this);
        } else {
            // FIXME Workaround #7427
            player.setRecovery();
        }

        if (isPlayerAvailable()) {
            player.changeFullscreen(false);
        }

        NavigationHelper.playOnPopupPlayer(activity, setupPlayQueueForIntent(), true);
    }

    /**
     * Opens the video player and records an explicit fullscreen request when requested.
     *
     * @param directlyFullscreenIfApplicable whether to request fullscreen directly
     */
    public void openVideoPlayer(final boolean directlyFullscreenIfApplicable) {
        if (directlyFullscreenIfApplicable) {
            // Make sure the bottom sheet turns out expanded. When this code kicks in the bottom
            // sheet could not have fully expanded yet, and thus be in the STATE_SETTLING state.
            // When the activity is rotated, and its state is saved and then restored, the bottom
            // sheet would forget what it was doing, since even if STATE_SETTLING is restored, it
            // doesn't tell which state it was settling to, and thus the bottom sheet settles to
            // STATE_COLLAPSED. This can be solved by manually setting the state that will be
            // restored (i.e. bottomSheetState) to STATE_EXPANDED.
            bottomSheetState = BottomSheetBehavior.STATE_EXPANDED;
            // Without a connected player there is nothing to ask here, but onServiceConnected()
            // issues the very same request as soon as the service started for this playback
            // connects, and the player keeps a request it cannot honor until it is set up.
            if (isPlayerAvailable()) {
                player.changeFullscreen(true);
            }
        }

        openMainPlayer();
    }

    /**
     * Passes the direct-fullscreen preference to {@link #openVideoPlayer(boolean)}.
     */
    public void openVideoPlayerAutoFullscreen() {
        openVideoPlayer(forceFullscreen
                || PlayerHelper.isStartMainPlayerFullscreenEnabled(requireContext()));
    }

    private void openNormalBackgroundPlayer() {
        // See UI changes while remote playQueue changes
        if (!isPlayerAvailable()) {
            playerHolder.startService(false, this);
        }

        NavigationHelper.playOnBackgroundPlayer(activity, setupPlayQueueForIntent(), true);
    }

    private void openMainPlayer() {
        if (!(isPlayerServiceAvailable() && playerHolder.getListener() != null)) {
            PlaybackStartupTrace.mark(pendingStartupTraceId, "waiting_for_player_service");
            playerHolder.startService(autoPlayEnabled, this);
            return;
        }
        if (currentInfo == null) {
            return;
        }

        final PlayQueue queue = setupPlayQueueForIntent();
        PlaybackStartupTrace.mark(pendingStartupTraceId, "play_queue_ready");

        // Video view can have elements visible from popup,
        // We hide it here but once it ready the view will be shown in handleIntent()
        if (playerService.getView() != null) {
            playerService.getView().setVisibility(View.GONE);
        }
        addVideoPlayerView();
        Context context = requireContext();
        final Intent playerIntent = NavigationHelper.getPlayerIntent(context,
                DeviceUtils.getPlayerServiceClass(), queue, true, autoPlayEnabled);
        PlaybackStartupTrace.attach(playerIntent, pendingStartupTraceId);
        ContextCompat.startForegroundService(activity, playerIntent);
    }

    /**
     * When the video detail fragment is already showing details for a video and the user opens a
     * new one, the video detail fragment changes all of its old data to the new stream, so if there
     * is a video player currently open it should be hidden. This method does exactly that. If
     * autoplay is enabled, the underlying player is not stopped completely, since it is going to
     * be reused in a few milliseconds and the flickering would be annoying.
     */
    private void hideMainPlayerOnLoadingNewStream() {
        if (!isPlayerServiceAvailable()
                || playerService.getView() == null
                || !player.videoPlayerSelected()) {
            return;
        }

        removeVideoPlayerView();
        if (isAutoplayEnabled()) {
            playerService.stopForImmediateReusing();
            playerService.getView().setVisibility(View.GONE);
        } else {
            playerHolder.stopService();
        }
    }

    /**
     * Runs the action right away, unless it would discard upcoming streams the user enqueued and
     * the user wants to be asked before that happens.
     *
     * @param newQueue  the queue which is going to replace the active one, or null if it is only
     *                  going to be created from the opened stream
     * @param onConfirm the action replacing the active queue
     */
    public void replaceQueueIfUserConfirms(@Nullable final PlayQueue newQueue,
                                           @NonNull final Runnable onConfirm) {
        @Nullable final PlayQueue activeQueue = isPlayerAvailable() ? player.getPlayQueue() : null;

        // The player is stopped if the user closed it, its queue is not in use anymore then
        if (activeQueue == null
                || !playerIsNotStopped()
                || !PlayerHelper.isClearingQueueConfirmationRequired(activity)
                || !activeQueue.hasUpcomingUserStreams()
                || (newQueue != null && activeQueue.equalStreams(newQueue))) {
            onConfirm.run();
            return;
        }

        new AlertDialog.Builder(activity)
                .setMessage(R.string.clear_queue_confirmation_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, (dialog, which) -> onConfirm.run())
                .show();
    }

    private PlayQueue setupPlayQueueForIntent() {
        PlayQueue queue = playQueue;
        // Size can be 0 because queue removes bad stream automatically when error occurs
        if (queue == null || queue.isEmpty()) {
            queue = new SinglePlayQueue(currentInfo);
        }

        return queue;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Utils
    //////////////////////////////////////////////////////////////////////////*/

    public void setForceFullscreen(final boolean force) {
        forceFullscreen = force;
    }

    public void setAutoPlay(final boolean autoPlay) {
        this.autoPlayEnabled = autoPlay;
    }

    private void startOnExternalPlayer(@NonNull final Context context,
                                       @NonNull final StreamInfo info,
                                       @NonNull final Stream selectedStream) {
        NavigationHelper.playOnExternalPlayer(context, currentInfo.getName(),
                currentInfo.getSubChannelName(), selectedStream);

        final HistoryRecordManager recordManager = new HistoryRecordManager(requireContext());
        disposables.add(recordManager.onViewed(info).onErrorComplete()
                .subscribe(
                        ignored -> { /* successful */ },
                        error -> Log.e(TAG, "Register view failure: ", error)
                ));
    }

    // This method overrides default behaviour when setAutoPlay() is called.
    // Don't auto play if the user selected an external player or disabled it in settings
    private boolean isAutoplayEnabled() {
        return autoPlayEnabled
                && (!isPlayerAvailable() || player.videoPlayerSelected())
                && bottomSheetState != BottomSheetBehavior.STATE_HIDDEN
                && (forceFullscreen || PlayerHelper.isAutoplayAllowedByUser(requireContext()));
    }

    private void addVideoPlayerView() {
        if (!isPlayerAvailable() || getView() == null) {
            return;
        }

        // The player view must stay in the same parent when entering or leaving fullscreen:
        // moving it destroys and recreates its video surface, which makes the video stay black
        // or buffer forever on devices with a slow decoder (TV boxes, Fire TV).
        final boolean fullscreen = player.isFullscreen();
        final ViewGroup target = binding.playerPlaceholder;

        // Check if viewHolder already contains a child
        if (player.getRootView().getParent() != target) {
            playerService.removeViewFromParent();
        }
        setHeightThumbnail();

        // Prevent from re-adding a view multiple times
        if (player.getRootView().getParent() == null) {
            target.addView(player.getRootView());
            if (currentInfo != null) {
                player.onMarkSeekbarRequested(currentInfo);
            }
        }

        setPageScrollable(!fullscreen);
        updateViewPagerVisibility();
        // Keep the DPAD focus from wandering into the hidden detail page
        setPageFocusBlocked(fullscreen, player.getRootView());

        if (fullscreen && DeviceUtils.isTv(getContext())) {
            // The focus is still on the detail page's thumbnail (drawn as a white frame) or on
            // the overlay button, both underneath the fullscreen player. Hand it to the player.
            binding.detailThumbnailRootLayout.clearFocus();
            player.getRootView().post(() -> {
                if (isPlayerAvailable() && player.isFullscreen()) {
                    player.getBinding().playPauseButton.requestFocus();
                }
            });
        }
    }

    /**
     * The fullscreen player fills the screen in the scrolling app bar. Lock the app bar so the
     * page below cannot be scrolled into view while in fullscreen.
     */
    private void setPageScrollable(final boolean scrollable) {
        final View collapsingToolbar = (View) binding.detailThumbnailContainer.getParent();
        if (collapsingToolbar == null
                || !(collapsingToolbar.getLayoutParams() instanceof AppBarLayout.LayoutParams)) {
            return;
        }
        final AppBarLayout.LayoutParams params =
                (AppBarLayout.LayoutParams) collapsingToolbar.getLayoutParams();
        final int flags = scrollable ? AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL : 0;
        if (params.getScrollFlags() != flags) {
            if (!scrollable) {
                binding.appBarLayout.setExpanded(true, false);
            }
            params.setScrollFlags(flags);
            binding.appBarLayout.requestLayout();
        }
    }

    /**
     * The fullscreen player stays inside the detail page (see {@link #addVideoPlayerView()}), so
     * the page cannot be blocked as a whole. Instead make every view around the player
     * unfocusable: the siblings along the path from the player up to the page root, and the
     * focusable ancestors on that path (the thumbnail, which draws a white frame when focused).
     */
    private void setPageFocusBlocked(final boolean blocked, @NonNull final View playerRoot) {
        // Always restore first: the page or the player view may have changed since last time
        for (final Map.Entry<View, SavedFocus> entry : blockedFocus.entrySet()) {
            entry.getValue().restore(entry.getKey());
        }
        blockedFocus.clear();
        if (!blocked || binding == null) {
            return;
        }
        final View pageRoot = binding.getRoot();
        View child = playerRoot;
        ViewGroup parent = child.getParent() instanceof ViewGroup
                ? (ViewGroup) child.getParent() : null;
        while (parent != null) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                final View sibling = parent.getChildAt(i);
                if (sibling != child) {
                    blockFocus(sibling);
                }
            }
            if (parent == pageRoot) {
                break;
            }
            if (parent.isFocusable()) {
                blockedFocus.put(parent, new SavedFocus(parent));
                parent.setFocusable(false);
            }
            child = parent;
            parent = child.getParent() instanceof ViewGroup
                    ? (ViewGroup) child.getParent() : null;
        }
    }

    /** Makes the view and all of its descendants unfocusable. */
    private void blockFocus(@NonNull final View view) {
        final ViewGroup group = view instanceof ViewGroup ? (ViewGroup) view : null;
        final boolean descendantsBlocked = group == null
                || group.getDescendantFocusability() == ViewGroup.FOCUS_BLOCK_DESCENDANTS;
        if (!view.isFocusable() && descendantsBlocked) {
            return;
        }
        blockedFocus.put(view, new SavedFocus(view));
        if (view.isFocusable()) {
            view.setFocusable(false);
        }
        if (group != null) {
            group.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
    }

    /** Focus state of a view before it was blocked by {@link #setPageFocusBlocked}. */
    private static final class SavedFocus {
        private final boolean wasFocusable;
        // keeps FOCUSABLE_AUTO instead of turning it into an explicit value on restore
        private final int focusable;
        private final boolean focusableInTouchMode;
        @Nullable
        private final Integer descendantFocusability;

        SavedFocus(@NonNull final View view) {
            wasFocusable = view.isFocusable();
            focusable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? view.getFocusable() : 0;
            focusableInTouchMode = view.isFocusableInTouchMode();
            descendantFocusability = view instanceof ViewGroup
                    ? ((ViewGroup) view).getDescendantFocusability() : null;
        }

        void restore(@NonNull final View view) {
            if (wasFocusable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    view.setFocusable(focusable);
                } else {
                    view.setFocusable(true);
                }
                view.setFocusableInTouchMode(focusableInTouchMode);
            }
            if (descendantFocusability != null) {
                ((ViewGroup) view).setDescendantFocusability(descendantFocusability);
            }
        }
    }

    private void removeVideoPlayerView() {
        if (isPlayerAvailable()) {
            setPageFocusBlocked(false, player.getRootView());
        }
        makeDefaultHeightForVideoPlaceholder();

        playerService.removeViewFromParent();
    }

    private void makeDefaultHeightForVideoPlaceholder() {
        if (getView() == null) {
            return;
        }

        binding.playerPlaceholder.getLayoutParams().height = FrameLayout.LayoutParams.MATCH_PARENT;
        binding.playerPlaceholder.requestLayout();
    }

    private final ViewTreeObserver.OnPreDrawListener preDrawListener =
            new ViewTreeObserver.OnPreDrawListener() {
                @Override
                public boolean onPreDraw() {
                    final DisplayMetrics metrics = getResources().getDisplayMetrics();

                    if (getView() != null) {
                        final int height = (DeviceUtils.isInMultiWindow(activity)
                                ? requireView()
                                : activity.getWindow().getDecorView()).getHeight();
                        setHeightThumbnail(height, metrics);
                        getView().getViewTreeObserver().removeOnPreDrawListener(preDrawListener);
                    }
                    return false;
                }
            };

    /**
     * Method which controls the size of thumbnail and the size of main player inside
     * a layout with thumbnail. It decides what height the player should have in both
     * screen orientations. It knows about multiWindow feature
     * and about videos with aspectRatio ZOOM (the height for them will be a bit higher,
     * {@link #MAX_PLAYER_HEIGHT})
     */
    private void setHeightThumbnail() {
        final DisplayMetrics metrics = getResources().getDisplayMetrics();
        final boolean isPortrait = metrics.heightPixels > metrics.widthPixels;
        requireView().getViewTreeObserver().removeOnPreDrawListener(preDrawListener);

        if (isPlayerAvailable() && player.isFullscreen()) {
            final int height = (DeviceUtils.isInMultiWindow(activity)
                    ? requireView()
                    : activity.getWindow().getDecorView()).getHeight();
            // Height is zero when the view is not yet displayed like after orientation change
            if (height != 0) {
                setHeightThumbnail(height, metrics);
            } else {
                requireView().getViewTreeObserver().addOnPreDrawListener(preDrawListener);
            }
        } else {
            final int height = (int) (isPortrait
                    ? metrics.widthPixels / (16.0f / 9.0f)
                    : metrics.heightPixels / 2.0f);
            setHeightThumbnail(height, metrics);
        }
    }

    private void setHeightThumbnail(final int newHeight, final DisplayMetrics metrics) {
        binding.detailThumbnailImageView.setLayoutParams(
                new FrameLayout.LayoutParams(
                        RelativeLayout.LayoutParams.MATCH_PARENT, newHeight));
        binding.detailThumbnailImageView.setMinimumHeight(newHeight);
        updateStickyPlayerLayout(newHeight);
        if (isPlayerAvailable()) {
            final int maxHeight = (int) (metrics.heightPixels * MAX_PLAYER_HEIGHT);
            player.getSurfaceView()
                    .setHeights(newHeight, player.isFullscreen() ? newHeight : maxHeight);
        }
    }

    private void updateStickyPlayerMode() {
        if (binding == null || activity == null) {
            return;
        }

        final SharedPreferences preferences = PreferenceManager
                .getDefaultSharedPreferences(requireContext());
        final boolean enableStickyPlayer = preferences.getBoolean(
                getString(R.string.pin_video_to_top_key), true)
                && !DeviceUtils.isLandscape(requireContext());

        stickyPlayerEnabled = enableStickyPlayer;
        moveThumbnailToContainer(enableStickyPlayer
                ? binding.stickyPlayerContainer
                : binding.detailThumbnailContainer);
        final int stickyPlayerVisibility = enableStickyPlayer ? View.VISIBLE : View.GONE;
        if (binding.stickyPlayerContainer.getVisibility() != stickyPlayerVisibility) {
            binding.stickyPlayerContainer.setVisibility(stickyPlayerVisibility);
        }
        updateStickyPlayerLayout(binding.detailThumbnailRootLayout.getHeight());
    }

    private void moveThumbnailToContainer(@NonNull final ViewGroup targetParent) {
        final ViewGroup currentParent = (ViewGroup) binding.detailThumbnailRootLayout.getParent();
        if (currentParent == targetParent) {
            return;
        }
        if (currentParent != null) {
            currentParent.removeView(binding.detailThumbnailRootLayout);
        }
        targetParent.addView(binding.detailThumbnailRootLayout);
    }

    private void updateStickyPlayerLayout(final int playerHeight) {
        if (binding == null) {
            return;
        }

        final int height = Math.max(playerHeight, binding.detailThumbnailImageView.getMinimumHeight());
        final ViewGroup.LayoutParams stickyParams = binding.stickyPlayerContainer.getLayoutParams();
        if (stickyParams != null) {
            final int stickyHeight = stickyPlayerEnabled ? height : 0;
            if (stickyParams.height != stickyHeight) {
                stickyParams.height = stickyHeight;
                binding.stickyPlayerContainer.setLayoutParams(stickyParams);
            }
        }

        final ViewGroup.LayoutParams mainContentParams = binding.detailMainContent.getLayoutParams();
        if (mainContentParams instanceof FrameLayout.LayoutParams) {
            final FrameLayout.LayoutParams frameLayoutParams = (FrameLayout.LayoutParams) mainContentParams;
            final int topMargin = stickyPlayerEnabled ? height : 0;
            if (frameLayoutParams.topMargin != topMargin) {
                frameLayoutParams.topMargin = topMargin;
                binding.detailMainContent.setLayoutParams(frameLayoutParams);
            }
        } else if (mainContentParams instanceof LinearLayout.LayoutParams) {
            final LinearLayout.LayoutParams linearLayoutParams = (LinearLayout.LayoutParams) mainContentParams;
            if (linearLayoutParams.topMargin != 0) {
                linearLayoutParams.topMargin = 0;
                binding.detailMainContent.setLayoutParams(linearLayoutParams);
            }
        }
    }

    private void showContent() {
        binding.detailContentRootHiding.setVisibility(View.VISIBLE);
    }

    protected void setInitialData(final int newServiceId,
                                  @Nullable final String newUrl,
                                  @NonNull final String newTitle,
                                  @Nullable final PlayQueue newPlayQueue) {
        this.serviceId = newServiceId;
        this.url = newUrl;
        this.title = newTitle;
        this.playQueue = newPlayQueue;
    }

    private void setErrorImage(final int imageResource) {
        if (binding == null || activity == null) {
            return;
        }

        binding.detailThumbnailImageView.setImageDrawable(
                AppCompatResources.getDrawable(requireContext(), imageResource));
        animate(binding.detailThumbnailImageView, false, 0, AnimationType.ALPHA,
                0, () -> animate(binding.detailThumbnailImageView, true, 500));
    }

    @Override
    public void handleError() {
        super.handleError();
        setErrorImage(R.drawable.not_available_monkey);

        if (binding.relatedItemsLayout != null) { // hide related streams for tablets
            binding.relatedItemsLayout.setVisibility(View.INVISIBLE);
        }

        // hide comments / related streams / description tabs
        binding.viewPager.setVisibility(View.GONE);
        binding.tabLayout.setVisibility(View.GONE);
    }

    private void setupBroadcastReceiver() {
        broadcastReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(final Context context, final Intent intent) {
                switch (intent.getAction()) {
                    case ACTION_SHOW_MAIN_PLAYER:
                        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                        break;
                    case ACTION_HIDE_MAIN_PLAYER:
                        bottomSheetBehavior.setState(BottomSheetBehavior.STATE_HIDDEN);
                        break;
                    case ACTION_PLAYER_STARTED:
                        // If the state is not hidden we don't need to show the mini player
                        if (bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_HIDDEN) {
                            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                        }
                        // Rebound to the service if it was closed via notification or mini player
                        if (!playerHolder.isBound()) {
                            playerHolder.startService(
                                    false, VideoDetailFragment.this);
                        }
                        break;
                    case ACTION_ENTER_FULLSCREEN:
                        if (player != null) {
                            moveFocusToMainFragment(false);
                            bottomSheetBehavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                            player.changeFullscreen(true);
                        }
                        break;
                }
            }
        };
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(ACTION_SHOW_MAIN_PLAYER);
        intentFilter.addAction(ACTION_HIDE_MAIN_PLAYER);
        intentFilter.addAction(ACTION_PLAYER_STARTED);
        intentFilter.addAction(ACTION_ENTER_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.registerReceiver(broadcastReceiver, intentFilter, Context.RECEIVER_EXPORTED);
        } else {
            activity.registerReceiver(broadcastReceiver, intentFilter);
        }
    }


    /*//////////////////////////////////////////////////////////////////////////
    // Orientation listener
    //////////////////////////////////////////////////////////////////////////*/

    /*//////////////////////////////////////////////////////////////////////////
    // Contract
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void showLoading() {

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        boolean shouldEllipsize = prefs.getBoolean(activity.getString(R.string.auto_ellipsize_key), false);

        super.showLoading();

        //if data is already cached, transition from VISIBLE -> INVISIBLE -> VISIBLE is not required
        if (!ExtractorHelper.isCached(serviceId, url, InfoItem.InfoType.STREAM)) {
            binding.detailContentRootHiding.setVisibility(View.INVISIBLE);
        }

        animate(binding.detailThumbnailPlayButton, false, 50);
        animate(binding.detailDurationView, false, 100);
        animate(binding.detailPositionView, false, 100);
        animate(binding.positionView, false, 50);

        binding.detailVideoTitleView.setText(title);
        binding.detailVideoTitleView.setMaxLines(shouldEllipsize? 1: 10);
        animate(binding.detailVideoTitleView, true, 0);

        binding.detailToggleSecondaryControlsView.setVisibility(View.GONE);
        binding.detailTitleRootLayout.setClickable(false);
        binding.detailSecondaryControlPanel.setVisibility(View.GONE);

        if (binding.relatedItemsLayout != null) {
            if (showRelatedItems) {
                binding.relatedItemsLayout.setVisibility(
                        isPlayerAvailable() && player.isFullscreen() ? View.GONE : View.INVISIBLE);
            } else {
                binding.relatedItemsLayout.setVisibility(View.GONE);
            }
        }

        PicassoHelper.cancelTag(PICASSO_VIDEO_DETAILS_TAG);
        binding.detailThumbnailImageView.setImageBitmap(null);
        binding.detailSubChannelThumbnailView.setImageBitmap(null);
    }

    @Override
    public void handleResult(@NonNull final StreamInfo info) {
        super.handleResult(info);

        currentInfo = info;
        setInitialData(info.getServiceId(), info.getOriginalUrl(), info.getName(), playQueue);

        updateTabs(info);

        animate(binding.detailThumbnailPlayButton, true, 200);
        binding.detailVideoTitleView.setText(title);

        binding.detailSubChannelThumbnailView.setVisibility(View.GONE);

        if (!isEmpty(info.getSubChannelName())) {
            displayBothUploaderAndSubChannel(info, activity);
        } else if (!isEmpty(info.getUploaderName())) {
            displayUploaderAsSubChannel(info, activity);
        } else {
            binding.detailUploaderTextView.setVisibility(View.GONE);
            binding.detailUploaderThumbnailView.setVisibility(View.GONE);
        }

        final Drawable buddyDrawable = AppCompatResources.getDrawable(activity, R.drawable.buddy);
        binding.detailSubChannelThumbnailView.setImageDrawable(buddyDrawable);
        binding.detailUploaderThumbnailView.setImageDrawable(buddyDrawable);

        if (info.getViewCount() >= 0) {
            if (info.getStreamType().equals(StreamType.AUDIO_LIVE_STREAM)) {
                binding.detailViewCountView.setText(Localization.listeningCount(activity,
                        info.getViewCount()));
            } else if (info.getStreamType().equals(StreamType.LIVE_STREAM)) {
                binding.detailViewCountView.setText(Localization
                        .localizeWatchingCount(activity, info.getViewCount()));
            } else {
                binding.detailViewCountView.setText(Localization
                        .localizeViewCount(activity, info.getViewCount()));
            }
            binding.detailViewCountView.setVisibility(View.VISIBLE);
        } else {
            binding.detailViewCountView.setVisibility(View.GONE);
        }

        if (info.getDislikeCount() == -1 && info.getLikeCount() == -1) {
            binding.detailThumbsDownImgView.setVisibility(View.VISIBLE);
            binding.detailThumbsUpImgView.setVisibility(View.VISIBLE);
            binding.detailThumbsUpCountView.setVisibility(View.GONE);
            binding.detailThumbsDownCountView.setVisibility(View.GONE);

            binding.detailThumbsDisabledView.setVisibility(View.VISIBLE);
        } else {
            final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
            boolean showDislikeCount = prefs.getBoolean(activity.getString(R.string.show_dislike_key), false);
            if (info.getDislikeCount() >= 0 && showDislikeCount) {
                binding.detailThumbsDownCountView.setText(Localization
                        .shortCount(activity, info.getDislikeCount()));
                binding.detailThumbsDownCountView.setVisibility(View.VISIBLE);
                binding.detailThumbsDownImgView.setVisibility(View.VISIBLE);
            } else {
                binding.detailThumbsDownCountView.setVisibility(View.GONE);
                binding.detailThumbsDownImgView.setVisibility(View.GONE);
            }

            if (info.getLikeCount() >= 0) {
                binding.detailThumbsUpCountView.setText(Localization.shortCount(activity,
                        info.getLikeCount()));
                binding.detailThumbsUpCountView.setVisibility(View.VISIBLE);
                binding.detailThumbsUpImgView.setVisibility(View.VISIBLE);
            } else {
                binding.detailThumbsUpCountView.setVisibility(View.GONE);
                binding.detailThumbsUpImgView.setVisibility(View.GONE);
            }
            binding.detailThumbsDisabledView.setVisibility(View.GONE);
        }

        if (info.getDuration() > 0) {
            binding.detailDurationView.setText(Localization.getDurationString(info.getDuration()));
            binding.detailDurationView.setBackgroundColor(
                    ContextCompat.getColor(activity, R.color.duration_background_color));
            animate(binding.detailDurationView, true, 100);
        } else if (info.getStreamType() == StreamType.LIVE_STREAM) {
            binding.detailDurationView.setText(R.string.duration_live);
            binding.detailDurationView.setBackgroundColor(
                    ContextCompat.getColor(activity, R.color.live_duration_background_color));
            animate(binding.detailDurationView, true, 100);
        } else {
            binding.detailDurationView.setVisibility(View.GONE);
        }

        binding.detailTitleRootLayout.setClickable(true);
        binding.detailToggleSecondaryControlsView.setRotation(0);
        binding.detailToggleSecondaryControlsView.setVisibility(View.VISIBLE);
        binding.detailSecondaryControlPanel.setVisibility(View.GONE);

        sortedVideoStreams = VideoStreamSelector.getSortedStreamVideosList(
                activity,
                info.getVideoStreams(),
                info.getVideoOnlyStreams(),
                false,
                false);
        selectedVideoStreamIndex = VideoStreamSelector
                .getDefaultResolutionIndex(activity, sortedVideoStreams);
        updateProgressInfo(info);
        initThumbnailViews(info);

        // Swap in DeArrow's honest title and thumbnail, if the user opted in. This must come
        // after initThumbnailViews, which loads the uploader's thumbnail: the original URL is
        // deliberately not handed over, so the binder only ever paints a replacement over the
        // top and never blanks this view.
        DeArrowBinder.bind(DeArrowRow.fromDetail(info.getServiceId(), info.getUrl()),
                binding.detailVideoTitleView, binding.detailThumbnailImageView);
        showMetaInfoInTextView(info.getMetaInfo(), binding.detailMetaInfoTextView,
                binding.detailMetaInfoSeparator, disposables);

        if (!isPlayerAvailable() || player.isStopped()) {
            updateOverlayData(info.getName(), info.getUploaderName(), info.getThumbnailUrl());
        }

        if (!info.getErrors().isEmpty()) {
            showSnackBarError(new ErrorInfo(info.getErrors(), UserAction.REQUESTED_STREAM,
                    info.getUrl(), info).asWarning());
        }

        binding.detailControlsDownload.setVisibility(info.getStreamType() == StreamType.LIVE_STREAM
                || info.getStreamType() == StreamType.AUDIO_LIVE_STREAM ? View.GONE : View.VISIBLE);

        final boolean noVideoStreams = info.getStreamType() != StreamType.LIVE_STREAM
                && info.getVideoStreams().isEmpty() && info.getVideoOnlyStreams().isEmpty();
        binding.detailControlsPopup.setVisibility(noVideoStreams ? View.GONE : View.VISIBLE);
        binding.detailThumbnailPlayButton.setImageResource(
                noVideoStreams ? R.drawable.ic_headset_shadow : R.drawable.ic_play_arrow_shadow);
    }

    private void displayUploaderAsSubChannel(final StreamInfo info, final Context context) {
        binding.detailSubChannelTextView.setText(info.getUploaderName());
        binding.detailSubChannelTextView.setVisibility(View.VISIBLE);
        binding.detailSubChannelTextView.setSelected(true);

        if (info.getUploaderSubscriberCount() > -1) {
            binding.detailUploaderTextView.setText(
                    Localization.shortSubscriberCount(context, info.getUploaderSubscriberCount()));
            binding.detailUploaderTextView.setVisibility(View.VISIBLE);
        } else {
            binding.detailUploaderTextView.setVisibility(View.GONE);
        }
    }

    private void displayBothUploaderAndSubChannel(final StreamInfo info, final Context context) {
        binding.detailSubChannelTextView.setText(info.getSubChannelName());
        binding.detailSubChannelTextView.setVisibility(View.VISIBLE);
        binding.detailSubChannelTextView.setSelected(true);

        binding.detailSubChannelThumbnailView.setVisibility(View.VISIBLE);

        final StringBuilder subText = new StringBuilder();
        if (!isEmpty(info.getUploaderName())) {
            subText.append(
                    String.format(getString(R.string.video_detail_by), info.getUploaderName()));
        }
        if (info.getUploaderSubscriberCount() > -1) {
            if (subText.length() > 0) {
                subText.append(Localization.DOT_SEPARATOR);
            }
            subText.append(
                    Localization.shortSubscriberCount(context, info.getUploaderSubscriberCount()));
        }

        if (subText.length() > 0) {
            binding.detailUploaderTextView.setText(subText);
            binding.detailUploaderTextView.setVisibility(View.VISIBLE);
            binding.detailUploaderTextView.setSelected(true);
        } else {
            binding.detailUploaderTextView.setVisibility(View.GONE);
        }
    }

    public void openDownloadDialog() {
        if (currentInfo == null) {
            return;
        }

        try {
            final DownloadDialog downloadDialog =
                    DownloadDialog.newInstance(activity, currentInfo);

            downloadDialog.show(activity.getSupportFragmentManager(), "downloadDialog");
        } catch (final Exception e) {
            ErrorUtil.showSnackbar(activity, new ErrorInfo(e, UserAction.DOWNLOAD_OPEN_DIALOG,
                    "Showing download dialog", currentInfo));
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Stream Results
    //////////////////////////////////////////////////////////////////////////*/

    private void updateProgressInfo(@NonNull final StreamInfo info) {
        if (positionSubscriber != null) {
            positionSubscriber.dispose();
        }
        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        final boolean playbackResumeEnabled = prefs
                .getBoolean(activity.getString(R.string.enable_watch_history_key), true)
                && prefs.getBoolean(activity.getString(R.string.enable_playback_resume_key), true);
        if (!playbackResumeEnabled) {
            if (playQueue == null || playQueue.getStreams().isEmpty()
                    || playQueue.getRecoveryPosition(playQueue.getIndex()) == RECOVERY_UNSET) {
                binding.positionView.setVisibility(View.INVISIBLE);
                binding.detailPositionView.setVisibility(View.GONE);
                // TODO: Remove this check when separation of concerns is done.
                //  (live streams weren't getting updated because they are mixed)
                if (!info.getStreamType().equals(StreamType.LIVE_STREAM)
                        && !info.getStreamType().equals(StreamType.AUDIO_LIVE_STREAM)) {
                    return;
                }
            } else {
                // Show saved position from backStack if user allows it
                showPlaybackProgress(playQueue.getRecoveryPosition(playQueue.getIndex()),
                        playQueue.getItem().getDuration() * 1000);
                animate(binding.positionView, true, 500);
                animate(binding.detailPositionView, true, 500);
            }
            return;
        }
        final HistoryRecordManager recordManager = new HistoryRecordManager(requireContext());

        // TODO: Separate concerns when updating database data.
        //  (move the updating part to when the loading happens)
        positionSubscriber = recordManager.loadStreamState(info)
                .subscribeOn(Schedulers.io())
                .onErrorComplete()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(state -> {
                    showPlaybackProgress(state.getProgressMillis(), info.getDuration() * 1000);
                    animate(binding.positionView, true, 500);
                    animate(binding.detailPositionView, true, 500);
                }, e -> {
                    if (DEBUG) {
                        e.printStackTrace();
                    }
                }, () -> {
                    binding.positionView.setVisibility(View.GONE);
                    binding.detailPositionView.setVisibility(View.GONE);
                });
    }

    private void showPlaybackProgress(final long progress, final long duration) {
        final int progressSeconds = (int) TimeUnit.MILLISECONDS.toSeconds(progress);
        final int durationSeconds = (int) TimeUnit.MILLISECONDS.toSeconds(duration);
        // If the old and the new progress values have a big difference then use
        // animation. Otherwise don't because it affects CPU
        final boolean shouldAnimate = Math.abs(binding.positionView.getProgress()
                - progressSeconds) > 2;
        binding.positionView.setMax(durationSeconds);
        if (shouldAnimate) {
            binding.positionView.setProgressAnimated(progressSeconds);
        } else {
            binding.positionView.setProgress(progressSeconds);
        }
        final String position = Localization.getDurationString(progressSeconds);
        if (position != binding.detailPositionView.getText()) {
            binding.detailPositionView.setText(position);
        }
        if (binding.positionView.getVisibility() != View.VISIBLE) {
            animate(binding.positionView, true, 100);
            animate(binding.detailPositionView, true, 100);
        }
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Player event listener
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onQueueUpdate(final PlayQueue queue) {
        playQueue = queue;
        if (DEBUG) {
            Log.d(TAG, "onQueueUpdate() called with: serviceId = ["
                    + serviceId + "], videoUrl = [" + url + "], name = ["
                    + title + "], playQueue = [" + playQueue + "]");
        }

        // This should be the only place where we push data to stack.
        // It will allow to have live instance of PlayQueue with actual information about
        // deleted/added items inside Channel/Playlist queue and makes possible to have
        // a history of played items
        @Nullable final StackItem stackPeek = stack.peek();
        if (stackPeek != null && !stackPeek.getPlayQueue().equals(queue)) {
            @Nullable final PlayerMediaItem playQueueItem = queue.getItem();
            if (playQueueItem != null) {
                stack.push(new StackItem(playQueueItem.getServiceId(), playQueueItem.getUrl(),
                        playQueueItem.getTitle(), queue));
                return;
            } // else continue below
        }

        @Nullable final StackItem stackWithQueue = findQueueInStack(queue);
        if (stackWithQueue != null) {
            // On every MainPlayer service's destroy() playQueue gets disposed and
            // no longer able to track progress. That's why we update our cached disposed
            // queue with the new one that is active and have the same history.
            // Without that the cached playQueue will have an old recovery position
            stackWithQueue.setPlayQueue(queue);
        }
    }

    @Override
    public void onPlaybackUpdate(final PlayerPlaybackState state,
                                 final RepeatMode repeatMode,
                                 final boolean shuffled,
                                 final PlayerPlaybackParameters parameters) {
        setOverlayPlayPauseImage(player != null && player.isPlaying());

        switch (state) {
            case PLAYING:
                if (binding.positionView.getAlpha() != 1.0f
                        && player.getPlayQueue() != null
                        && player.getPlayQueue().getItem() != null
                        && player.getPlayQueue().getItem().getUrl().equals(url)) {
                    animate(binding.positionView, true, 100);
                    animate(binding.detailPositionView, true, 100);
                }
                break;
        }
    }

    @Override
    public void onProgressUpdate(final int currentProgress,
                                 final int duration,
                                 final int bufferPercent) {
        // Progress updates every second even if media is paused. It's useless until playing
        if (!player.isPlaying() || playQueue == null) {
            return;
        }

        getSponsorBlockFragment().ifPresent(
                fragment -> fragment.setCurrentProgress(currentProgress));

        if (player.getPlayQueue().getItem().getUrl().equals(url)) {
            showPlaybackProgress(currentProgress, duration);
        }
    }

    @Override
    public void onMetadataUpdate(final StreamInfo info, final PlayQueue queue) {
        if (player != null) {
            final SponsorBlockMode mode = SponsorBlockHelper.getSkippingMode(requireContext());
            getSponsorBlockFragment().ifPresent(
                    fragment -> fragment.setSponsorBlockMode(mode));
        }
        final StackItem item = findQueueInStack(queue);
        if (item != null) {
            // When PlayQueue can have multiple streams (PlaylistPlayQueue or ChannelPlayQueue)
            // every new played stream gives new title and url.
            // StackItem contains information about first played stream. Let's update it here
            item.setTitle(info.getName());
            item.setUrl(info.getUrl());
        }
        // They are not equal when user watches something in popup while browsing in fragment and
        // then changes screen orientation. In that case the fragment will set itself as
        // a service listener and will receive initial call to onMetadataUpdate()
        if (!queue.equals(playQueue)) {
            return;
        }

        updateOverlayData(info.getName(), info.getUploaderName(), info.getThumbnailUrl());
        if (currentInfo != null && info.getUrl().equals(currentInfo.getUrl())) {
            return;
        }

        currentInfo = info;
        setInitialData(info.getServiceId(), info.getUrl(), info.getName(), queue);
        setAutoPlay(false);
        // Delay execution just because it freezes the main thread, and while playing
        // next/previous video you see visual glitches
        // (when non-vertical video goes after vertical video)
        prepareAndHandleInfoIfNeededAfterDelay(info, true, 200);
    }

    @Override
    public void onPlayerError(final PlayerError error, final boolean isCatchableException) {
        if (!isCatchableException) {
            // Properly exit from fullscreen
            if (isPlayerAvailable()) {
                player.changeFullscreen(false);
            }
            hideMainPlayerOnLoadingNewStream();
        }
    }

    @Override
    public void onServiceStopped() {
        if (binding != null) {
            setOverlayPlayPauseImage(false);
            if (currentInfo != null) {
                updateOverlayData(currentInfo.getName(),
                        currentInfo.getUploaderName(),
                        currentInfo.getThumbnailUrl());
            }
        }
    }

    @Override
    public void onFullscreenStateChanged(final boolean fullscreen) {
        updateBottomSheetDraggableForFullscreen();
        setupBrightness();
        if (!isPlayerAndPlayerServiceAvailable()
                || playerService.getView() == null
                || player.getParentActivity() == null) {
            return;
        }

        final View view = playerService.getView();
        final ViewGroup parent = (ViewGroup) view.getParent();
        if (parent == null) {
            return;
        }

        if (fullscreen) {
            hideSystemUiIfNeeded();
        } else {
            showSystemUi();
        }

        if (binding.relatedItemsLayout != null) {
            binding.relatedItemsLayout.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
        }
        scrollToTop();

        addVideoPlayerView();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Player related utils
    //////////////////////////////////////////////////////////////////////////*/

    private void showSystemUi() {
        if (DEBUG) {
            Log.d(TAG, "showSystemUi() called");
        }

        if (activity == null) {
            return;
        }

        // Prevent jumping of the player on devices with cutout
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activity.getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
        }
        activity.getWindow().getDecorView().setSystemUiVisibility(0);
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        activity.getWindow().setStatusBarColor(ThemeHelper.resolveColorFromAttr(
                requireContext(), android.R.attr.colorPrimary));
    }

    private void hideSystemUi() {
        if (DEBUG) {
            Log.d(TAG, "hideSystemUi() called");
        }

        if (activity == null) {
            return;
        }

        // Prevent jumping of the player on devices with cutout
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activity.getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        int visibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;

        // In multiWindow mode status bar is not transparent for devices with cutout
        // if I include this flag. So without it is better in this case
        final boolean isInMultiWindow = DeviceUtils.isInMultiWindow(activity);
        if (!isInMultiWindow) {
            visibility |= View.SYSTEM_UI_FLAG_FULLSCREEN;
        }
        activity.getWindow().getDecorView().setSystemUiVisibility(visibility);

        if (isInMultiWindow || isPlayerAvailable() && player.isFullscreen()) {
            activity.getWindow().setStatusBarColor(Color.TRANSPARENT);
            activity.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        }
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }

    // Listener implementation
    public void hideSystemUiIfNeeded() {
        if (isPlayerAvailable()
                && player.isFullscreen()
                && bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
            hideSystemUi();
        }
    }

    private boolean playerIsNotStopped() {
        return isPlayerAvailable() && !player.isStopped();
    }

    private void restoreDefaultBrightness() {
        final WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
        if (lp.screenBrightness == -1) {
            return;
        }

        // Restore the old  brightness when fragment.onPause() called or
        // when a player is in portrait
        lp.screenBrightness = -1;
        activity.getWindow().setAttributes(lp);
    }

    private void setupBrightness() {
        if (activity == null) {
            return;
        }

        final WindowManager.LayoutParams lp = activity.getWindow().getAttributes();
        if (!isPlayerAvailable()
                || !player.videoPlayerSelected()
                || !player.isFullscreen()
                || bottomSheetState != BottomSheetBehavior.STATE_EXPANDED) {
            // Apply system brightness when the player is not in fullscreen
            restoreDefaultBrightness();
        } else {
            // Do not restore if user has disabled brightness gesture
            if (!PlayerHelper.isBrightnessGestureEnabled(activity)) {
                return;
            }
            // Restore already saved brightness level
            final float brightnessLevel = PlayerHelper.getScreenBrightness(activity);
            if (brightnessLevel == lp.screenBrightness) {
                return;
            }
            lp.screenBrightness = brightnessLevel;
            activity.getWindow().setAttributes(lp);
        }
    }

    /*
     * Means that the player fragment was swiped away via BottomSheetLayout
     * and is empty but ready for any new actions. See cleanUp()
     * */
    private boolean wasCleared() {
        return url == null;
    }

    @Nullable
    private StackItem findQueueInStack(final PlayQueue queue) {
        StackItem item = null;
        final Iterator<StackItem> iterator = stack.descendingIterator();
        while (iterator.hasNext()) {
            final StackItem next = iterator.next();
            if (next.getPlayQueue().equals(queue)) {
                item = next;
                break;
            }
        }
        return item;
    }

    private void showExternalPlaybackDialog() {
        if (sortedVideoStreams == null) {
            return;
        }
        final CharSequence[] resolutions = new CharSequence[sortedVideoStreams.size()];
        for (int i = 0; i < sortedVideoStreams.size(); i++) {
            resolutions[i] = sortedVideoStreams.get(i).getResolution();
        }
        final AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.open_in_browser, (dialog, i) ->
                        ShareUtils.openUrlInBrowser(requireActivity(), url)
                );
        // Maybe there are no video streams available, show just `open in browser` button
        if (resolutions.length > 0) {
            builder.setSingleChoiceItems(resolutions, selectedVideoStreamIndex, (dialog, i) -> {
                        dialog.dismiss();
                        startOnExternalPlayer(activity, currentInfo, sortedVideoStreams.get(i));
                    }
            );
        }
        builder.show();
    }

    /*
     * Remove unneeded information while waiting for a next task
     * */
    private void cleanUp() {
        // New beginning
        stack.clear();
        if (currentWorker != null) {
            currentWorker.dispose();
        }
        playerHolder.stopService();
        setInitialData(0, null, "", null);
        currentInfo = null;
        updateOverlayData(null, null, null);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Bottom mini player
    //////////////////////////////////////////////////////////////////////////*/

    /**
     * That's for Android TV support. Move focus from main fragment to the player or back
     * based on what is currently selected
     *
     * @param toMain if true than the main fragment will be focused or the player otherwise
     */
    private void moveFocusToMainFragment(final boolean toMain) {
        setupBrightness();
        final ViewGroup mainFragment = requireActivity().findViewById(R.id.fragment_holder);
        // Hamburger button steels a focus even under bottomSheet
        final Toolbar toolbar = requireActivity().findViewById(R.id.toolbar);
        final int afterDescendants = ViewGroup.FOCUS_AFTER_DESCENDANTS;
        final int blockDescendants = ViewGroup.FOCUS_BLOCK_DESCENDANTS;
        if (toMain) {
            mainFragment.setDescendantFocusability(afterDescendants);
            toolbar.setDescendantFocusability(afterDescendants);
            ((ViewGroup) requireView()).setDescendantFocusability(blockDescendants);
            // Only focus the mainFragment if the mainFragment (e.g. search-results)
            // or the toolbar (e.g. Textfield for search) don't have focus.
            // This was done to fix problems with the keyboard input, see also #7490
            if (!mainFragment.hasFocus() && !toolbar.hasFocus()) {
                mainFragment.requestFocus();
            }
        } else {
            mainFragment.setDescendantFocusability(blockDescendants);
            toolbar.setDescendantFocusability(blockDescendants);
            ((ViewGroup) requireView()).setDescendantFocusability(afterDescendants);
            // Only focus the player if it not already has focus
            if (!binding.getRoot().hasFocus()) {
                binding.detailThumbnailRootLayout.requestFocus();
            }
        }
    }

    /**
     * When the mini player exists the view underneath it is not touchable.
     * Bottom padding should be equal to the mini player's height in this case
     *
     * @param showMore whether main fragment should be expanded or not
     */
    private void manageSpaceAtTheBottom(final boolean showMore) {
        final int peekHeight = getResources().getDimensionPixelSize(R.dimen.mini_player_height);
        final ViewGroup holder = requireActivity().findViewById(R.id.fragment_holder);
        final int newBottomPadding;
        if (showMore) {
            newBottomPadding = 0;
        } else {
            newBottomPadding = peekHeight;
        }
        if (holder.getPaddingBottom() == newBottomPadding) {
            return;
        }
        holder.setPadding(holder.getPaddingLeft(),
                holder.getPaddingTop(),
                holder.getPaddingRight(),
                newBottomPadding);
    }

    /**
     * While the player is in fullscreen the bottom-sheet drag gesture (which collapses the whole
     * page into the mini player) must never start: a vertical swipe in fullscreen belongs to the
     * player's own gesture handling (exit fullscreen / volume / brightness).
     *
     * <p>The one exception is the swipe-down-to-minimize gesture, which is exactly that sheet
     * drag and is offered as an alternative to swiping down to exit fullscreen (the two are
     * mutually exclusive in the gesture settings).
     *
     * <p>Material's {@link BottomSheetBehavior#setDraggable(boolean)} makes
     * {@code onInterceptTouchEvent} bail out on the very first check, so the sheet can no longer
     * steal the touch stream from the player (not even via the initial-move race or the two-finger
     * branch in {@link org.schabi.newpipe.player.event.CustomBottomSheetBehavior}).
     */
    private void updateBottomSheetDraggableForFullscreen() {
        if (bottomSheetBehavior == null || activity == null) {
            return;
        }
        final boolean inFullscreen = isPlayerAvailable() && player.isFullscreen();
        final boolean minimizeBySheet = inFullscreen
                && PlayerHelper.getMinimizeGestureMode(requireContext())
                == PlayerHelper.MinimizeGestureMode.MINIMIZE_GESTURE_FULLSCREEN_AND_NON_FULLSCREEN;
        bottomSheetBehavior.setDraggable(!inFullscreen || minimizeBySheet);
    }

    private void setupBottomPlayer() {
        final CoordinatorLayout.LayoutParams params =
                (CoordinatorLayout.LayoutParams) binding.appBarLayout.getLayoutParams();
        final AppBarLayout.Behavior behavior = (AppBarLayout.Behavior) params.getBehavior();

        final FrameLayout bottomSheetLayout = activity.findViewById(R.id.fragment_player_holder);
        bottomSheetBehavior = BottomSheetBehavior.from(bottomSheetLayout);
        bottomSheetState = sanitizeBottomSheetState(bottomSheetState);
        final int restoredState = bottomSheetState;
        final int peekHeight = getResources().getDimensionPixelSize(R.dimen.mini_player_height);
        // The player may already be in fullscreen when this view is (re)created
        // (e.g. after a rotation while playing fullscreen): keep the drag disabled in that case.
        updateBottomSheetDraggableForFullscreen();
        if (restoredState != BottomSheetBehavior.STATE_HIDDEN) {
            manageSpaceAtTheBottom(false);
            // Set the peek height before the state: the collapsed offset is computed from it.
            bottomSheetBehavior.setPeekHeight(peekHeight);
        }
        bottomSheetBehavior.setState(restoredState);
        applyOverlayForState(restoredState);
        // BottomSheetBehavior restores its own state silently (i.e. without onStateChanged) when
        // the activity's view hierarchy is restored, and this can happen after this method ran
        // and leaves the mini player overlay visible over an expanded detail page. Re-apply the
        // state saved in this fragment once the view has actually been laid out.
        syncPlayerSheetStateAfterLayout(restoredState, peekHeight);

        bottomSheetBehavior.setBottomSheetCallback(new BottomSheetBehavior.BottomSheetCallback() {
            @Override
            public void onStateChanged(@NonNull final View bottomSheet, final int newState) {
                bottomSheetState = newState;
                try {
                    switch (newState) {
                        case BottomSheetBehavior.STATE_HIDDEN:
                            moveFocusToMainFragment(true);
                            manageSpaceAtTheBottom(true);

                            bottomSheetBehavior.setPeekHeight(0);
                            cleanUp();
                            applyOverlayForState(newState);
                            break;
                        case BottomSheetBehavior.STATE_EXPANDED:
                            moveFocusToMainFragment(false);
                            manageSpaceAtTheBottom(false);

                            bottomSheetBehavior.setPeekHeight(peekHeight);
                            // Disable click because overlay buttons located on top of buttons
                            // from the player
                            applyOverlayForState(newState);
                            hideSystemUiIfNeeded();
                            if (isPlayerAvailable()
                                    && player.isPlaying()
                                    && player.videoPlayerSelected()) {
                                player.startBCPlayer();
                            }
                            break;
                        case BottomSheetBehavior.STATE_COLLAPSED:
                            moveFocusToMainFragment(true);
                            manageSpaceAtTheBottom(false);

                            bottomSheetBehavior.setPeekHeight(peekHeight);

                            applyOverlayForState(newState);
                            if (isPlayerAvailable() && player.isFullscreen()) {
                                // Minimized by swiping down inside fullscreen: the player view
                                // must leave fullscreen too, otherwise the full-size layout is
                                // squeezed into the mini player and can't be interacted with.
                                // Keep the orientation: rotating back to portrait is unwanted.
                                player.exitFullscreenLayoutOnly();
                            }
                            if (isPlayerAvailable()) {
                                player.closeItemsList();
                                player.pauseBCPlayer();
                            }
                            break;
                        case BottomSheetBehavior.STATE_DRAGGING:
                        case BottomSheetBehavior.STATE_SETTLING:
                            binding.overlayLayout.setVisibility(View.VISIBLE);
                            if (isPlayerAvailable() && player.isFullscreen()) {
                                showSystemUi();
                            }
                            if (isPlayerAvailable() && player.isControlsVisible()) {
                                player.hideControls(0, 0);
                            }
                            break;
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }

            @Override
            public void onSlide(@NonNull final View bottomSheet, final float slideOffset) {
                try {
                    setOverlayLook(binding.appBarLayout, behavior, slideOffset);
                } catch (Exception e) {
                    e.printStackTrace();
                }

            }
        });

        // User opened a new page and the player will hide itself
        activity.getSupportFragmentManager().addOnBackStackChangedListener(() -> {
            try {
                List<Fragment> fragments = activity.getSupportFragmentManager().getFragments();
                Fragment currentFragment = fragments.get(fragments.size() - 1);
                if (shouldTriggerCollapse(currentFragment) &&
                        bottomSheetBehavior.getState() == BottomSheetBehavior.STATE_EXPANDED) {
                    bottomSheetBehavior.setState(BottomSheetBehavior.STATE_COLLAPSED);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }

        });
    }

    static boolean isStableBottomSheetState(final int state) {
        return state == BottomSheetBehavior.STATE_COLLAPSED
                || state == BottomSheetBehavior.STATE_EXPANDED
                || state == BottomSheetBehavior.STATE_HALF_EXPANDED
                || state == BottomSheetBehavior.STATE_HIDDEN;
    }

    static int sanitizeBottomSheetState(final int state) {
        return isStableBottomSheetState(state)
                ? state
                : BottomSheetBehavior.STATE_COLLAPSED;
    }

    private boolean shouldTriggerCollapse(Fragment fragment) {
        // 定义需要排除的Fragment类型列表
        List<Class<? extends Fragment>> excludedFragments = Arrays.asList(
                CommentsFragment.class,
                CommentReplyFragment.class
        );

        // 检查当前Fragment是否在排除列表中
        return excludedFragments.stream()
                .noneMatch(clazz -> clazz.isInstance(fragment));
    }

    private void updateOverlayData(@Nullable final String overlayTitle,
                                   @Nullable final String uploader,
                                   @Nullable final String thumbnailUrl) {
        binding.overlayTitleTextView.setText(isEmpty(overlayTitle) ? "" : overlayTitle);
        binding.overlayChannelTextView.setText(isEmpty(uploader) ? "" : uploader);
        binding.overlayThumbnail.setImageResource(R.drawable.dummy_thumbnail_dark);
        PicassoHelper.loadScaledDownThumbnail(getContext(), thumbnailUrl).tag(PICASSO_VIDEO_DETAILS_TAG)
                .into(binding.overlayThumbnail);
    }

    private void setOverlayPlayPauseImage(final boolean playerIsPlaying) {
        final int drawable = playerIsPlaying
                ? R.drawable.ic_pause
                : R.drawable.ic_play_arrow;
        binding.overlayPlayPauseButton.setImageResource(drawable);
    }

    private void setOverlayLook(final AppBarLayout appBar,
                                final AppBarLayout.Behavior behavior,
                                final float slideOffset) {
        // SlideOffset < 0 when mini player is about to close via swipe.
        // Stop animation in this case
        if (behavior == null || slideOffset < 0) {
            return;
        }
        if (slideOffset < 1) {
            binding.overlayLayout.setVisibility(View.VISIBLE);
        }
        binding.overlayLayout.setAlpha(Math.min(MAX_OVERLAY_ALPHA, 1 - slideOffset));
        // These numbers are not special. They just do a cool transition
        behavior.setTopAndBottomOffset(
                (int) (-binding.detailThumbnailImageView.getHeight() * 2 * (1 - slideOffset) / 3));
        appBar.requestLayout();
        if (slideOffset >= 1) {
            binding.overlayLayout.setVisibility(View.INVISIBLE);
        }
    }

    /**
     * Shows or hides the mini player overlay (and moves the detail AppBar) so that it matches the
     * given bottom sheet state.
     *
     * <p>This must not rely on {@link BottomSheetBehavior.BottomSheetCallback#onStateChanged}
     * having been called for the state: {@link BottomSheetBehavior} restores its own state without
     * dispatching that callback, and this fragment restores its state separately.
     */
    private void applyOverlayForState(final int state) {
        if (binding == null) {
            return;
        }
        final AppBarLayout.Behavior appBarBehavior = getAppBarBehavior();
        switch (state) {
            case BottomSheetBehavior.STATE_COLLAPSED:
                binding.overlayLayout.setVisibility(View.VISIBLE);
                binding.overlayLayout.setAlpha(MAX_OVERLAY_ALPHA);
                setOverlayElementsClickable(true);
                setOverlayLook(binding.appBarLayout, appBarBehavior, 0);
                break;
            case BottomSheetBehavior.STATE_EXPANDED:
                binding.overlayLayout.setAlpha(0);
                binding.overlayLayout.setVisibility(View.INVISIBLE);
                setOverlayElementsClickable(false);
                setOverlayLook(binding.appBarLayout, appBarBehavior, 1);
                break;
            case BottomSheetBehavior.STATE_HIDDEN:
            case BottomSheetBehavior.STATE_HALF_EXPANDED:
            default:
                // Don't leave the translucent overlay over the detail page for states which don't
                // show the mini player bar.
                binding.overlayLayout.setAlpha(0);
                binding.overlayLayout.setVisibility(View.INVISIBLE);
                setOverlayElementsClickable(false);
                setOverlayLook(binding.appBarLayout, appBarBehavior, 1);
                break;
        }
    }

    @Nullable
    private AppBarLayout.Behavior getAppBarBehavior() {
        if (binding == null) {
            return null;
        }
        final CoordinatorLayout.LayoutParams params =
                (CoordinatorLayout.LayoutParams) binding.appBarLayout.getLayoutParams();
        final CoordinatorLayout.Behavior<?> appBarBehavior = params.getBehavior();
        return appBarBehavior instanceof AppBarLayout.Behavior
                ? (AppBarLayout.Behavior) appBarBehavior
                : null;
    }

    /**
     * Re-applies the state saved in this fragment after the first layout pass, once the activity's
     * view hierarchy (and therefore the bottom sheet) has been restored. The behavior's own state
     * restoration does not call {@link BottomSheetBehavior.BottomSheetCallback#onStateChanged}, so
     * without this the overlay could stay visible while the sheet is expanded.
     */
    private void syncPlayerSheetStateAfterLayout(final int state, final int peekHeight) {
        if (binding == null) {
            return;
        }
        final View root = binding.getRoot();
        root.getViewTreeObserver().addOnGlobalLayoutListener(
                new ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (!root.getViewTreeObserver().isAlive()) {
                            return;
                        }
                        root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        if (binding == null || bottomSheetBehavior == null) {
                            return;
                        }
                        bottomSheetState = state;
                        if (state != BottomSheetBehavior.STATE_HIDDEN) {
                            manageSpaceAtTheBottom(false);
                            bottomSheetBehavior.setPeekHeight(peekHeight);
                        }
                        // Force the sheet to the saved state: the behavior may already claim to be
                        // in that state while its view is still laid out at the opposite offset.
                        bottomSheetBehavior.setState(state);
                        applyOverlayForState(state);
                    }
                });
    }

    private void setOverlayElementsClickable(final boolean enable) {
        binding.overlayLayout.setDescendantFocusability(enable
                ? ViewGroup.FOCUS_AFTER_DESCENDANTS
                : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        binding.overlayLayout.setImportantForAccessibility(enable
                ? View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        binding.overlayThumbnail.setClickable(enable);
        binding.overlayThumbnail.setLongClickable(enable);
        binding.overlayMetadataLayout.setClickable(enable);
        binding.overlayMetadataLayout.setLongClickable(enable);
        binding.overlayButtonsLayout.setClickable(enable);
        binding.overlayPlayPauseButton.setClickable(enable);
        binding.overlayCloseButton.setClickable(enable);
        binding.overlayPlayQueueButton.setClickable(enable);
    }

    // helpers to check the state of player and playerService
    boolean isPlayerAvailable() {
        return (player != null);
    }

    boolean isPlayerServiceAvailable() {
        return (playerService != null);
    }

    boolean isPlayerAndPlayerServiceAvailable() {
        return (player != null && playerService != null);
    }

    private Optional<SponsorBlockFragment> getSponsorBlockFragment() {
        final int sponsorBlockTabPos = pageAdapter.getItemPositionByTitle(SPONSOR_BLOCK_TAB_TAG);

        if (sponsorBlockTabPos < 0) {
            return Optional.empty();
        }

        final Fragment fragment = pageAdapter.getItem(sponsorBlockTabPos);

        if (fragment instanceof SponsorBlockFragment) {
            return Optional.of((SponsorBlockFragment) fragment);
        } else {
            return Optional.empty();
        }
    }

    @Override
    public void onSkippingEnabledChanged(final boolean newValue) {
        if (player == null) {
            return;
        }

        player.setSponsorBlockMode(newValue
                ? SponsorBlockMode.ENABLED
                : SponsorBlockMode.DISABLED);
    }

    @Override
    public void onRequestNewPendingSegment(final int startTime, final int endTime) {
        if (currentInfo == null) {
            return;
        }

        if (player == null) {
            return;
        }

        currentInfo.removeSponsorBlockSegment("TEMP");

        final SponsorBlockSegment segment = new SponsorBlockSegment(
                "TEMP",
                startTime,
                endTime,
                SponsorBlockCategory.PENDING,
                SponsorBlockAction.SKIP,
                currentInfo.getServiceId());

        currentInfo.addSponsorBlockSegment(segment);

        player.onMarkSeekbarRequested(currentInfo);

        getSponsorBlockFragment().ifPresent(SponsorBlockFragment::refreshSponsorBlockSegments);
    }

    @Override
    public void onRequestClearPendingSegment() {
        if (currentInfo == null) {
            return;
        }

        if (player == null) {
            return;
        }

        currentInfo.removeSponsorBlockSegment("TEMP");

        player.onMarkSeekbarRequested(currentInfo);

        getSponsorBlockFragment().ifPresent(SponsorBlockFragment::refreshSponsorBlockSegments);
    }

    @Override
    public void onRequestSubmitPendingSegment(final SponsorBlockSegment newSegment) {
        if (currentInfo == null) {
            return;
        }

        if (player == null) {
            return;
        }

        final Context context = requireContext();
        final String userId = SponsorBlockHelper.getUserId(context);

        submitSegmentSubscriber = Single.fromCallable(() ->
                        SponsorBlockExtractorHelper.submitSponsorBlockSegment(
                                currentInfo,
                                newSegment,
                                SponsorBlockExtractorHelper.getApiUrl(currentInfo),
                                userId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(response -> {
                    final int responseCode = response.responseCode();

                    // 200 = all good
                    // 409 = all good, but the request timed out
                    if (responseCode != 200 && responseCode != 409) {
                        String message = response.responseMessage();
                        if (message.equals("")) {
                            message = "Error " + responseCode;
                        }
                        Toast.makeText(context,
                                message,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }

                    currentInfo.removeSponsorBlockSegment("TEMP");
                    currentInfo.addSponsorBlockSegment(newSegment);

                    player.onMarkSeekbarRequested(currentInfo);

                    getSponsorBlockFragment().ifPresent(
                            SponsorBlockFragment::clearPendingSegment);

                    new AlertDialog
                            .Builder(context)
                            .setMessage(R.string.sponsor_block_upload_success_message)
                            .setPositiveButton(R.string.ok, (d, w) -> d.dismiss())
                            .show();
                }, throwable -> {
                    if (throwable instanceof NullPointerException) {
                        return;
                    }
                    ErrorUtil.showSnackbar(context,
                            new ErrorInfo(throwable, UserAction.USER_REPORT,
                                    "Submit SponsorBlock segment"));
                });
    }

    @Override
    public void onSeekToRequested(final long positionMillis) {
        if (player == null) {
            return;
        }

        player.seekTo(positionMillis);
    }
}
