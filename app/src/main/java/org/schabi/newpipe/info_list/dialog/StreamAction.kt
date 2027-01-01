package org.schabi.newpipe.info_list.dialog

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.disposables.CompositeDisposable
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.download.DownloadDialog
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.local.dialog.PlaylistDialog
import org.schabi.newpipe.local.history.HistoryRecordManager
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.player.playqueue.SinglePlayQueue
import org.schabi.newpipe.util.NavigationHelper
import org.schabi.newpipe.util.SparseItemUtil
import org.schabi.newpipe.util.StreamTypeUtil
import org.schabi.newpipe.util.external_communication.ShareUtils
import org.schabi.newpipe.util.external_communication.YoutubeTempPlaylistHelper
import org.schabi.newpipe.util.selection.SelectionDownloadHelper

/** Shared by the long-press dialog and selection toolbar, in dialog order. */
enum class StreamAction(
    @StringRes val title: Int,
    @DrawableRes val icon: Int = 0,
    val toolbarOrder: Int = 10,
    val playback: Boolean = false,
    private val singleOnly: Boolean = false,
    private val visible: StreamActionContext.() -> Boolean = { true },
    private val run: StreamActionContext.() -> Unit
) {
    ENQUEUE(R.string.enqueue_stream, playback = true,
        visible = { selectionMode || PlayerHolder.getInstance().isPlayQueueReady }, run = {
        withQueue { NavigationHelper.enqueueOnPlayer(context, it) }
    }),
    ENQUEUE_NEXT(R.string.enqueue_next_stream, playback = true,
        visible = { PlayerHolder.getInstance().queueSize > 1 }, run = {
        withQueue { NavigationHelper.enqueueNextOnPlayer(context, it) }
    }),
    START_HERE_ON_BACKGROUND(R.string.start_here_on_background, playback = true, run = {
        withQueue { NavigationHelper.playOnBackgroundPlayer(context, it, !selectionMode) }
    }),
    START_HERE_ON_POPUP(R.string.start_here_on_popup, playback = true,
        visible = { types.any(StreamTypeUtil::supportsPopup) }, run = {
        withQueue(items.filter { StreamTypeUtil.supportsPopup(it.streamType) }) {
            NavigationHelper.playOnPopupPlayer(context, it, !selectionMode)
        }
    }),
    DOWNLOAD(R.string.download, R.drawable.ic_file_download, toolbarOrder = 3, run = {
        if (selectionMode) {
            SelectionDownloadHelper.showDownloadDialog(context, items)
        } else {
            val item = items.single()
            SparseItemUtil.fetchStreamInfoAndSaveToDatabase(context, item.serviceId, item.url) { info ->
                if (fragment.isAdded) {
                    DownloadDialog.newInstance(context, info)
                        .show(fragment.childFragmentManager, "downloadDialog")
                }
            }
        }
    }),
    APPEND_PLAYLIST(R.string.add_to_playlist, R.drawable.ic_playlist_add, toolbarOrder = 1, run = {
        disposables.add(PlaylistDialog.createCorrespondingDialog(context, entities) {
            it.show(fragment.parentFragmentManager, "StreamAction@playlist")
        })
    }),
    SHARE(R.string.share, run = {
        val item = items.singleOrNull()
        if (item != null) {
            ShareUtils.shareText(context, item.name, item.url, item.thumbnailUrl)
        } else {
            val title = context.getString(R.string.selection_count, items.size)
            val hasYoutubeVideos =
                items.any { YoutubeTempPlaylistHelper.isYoutubeStream(it.serviceId) }

            val builder = AlertDialog.Builder(context)
                .setTitle(R.string.share)
                .setMessage(R.string.share_playlist_with_titles_message)
                .setCancelable(true)
                .setPositiveButton(R.string.share_playlist_with_titles) { _, _ ->
                    val text = items.joinToString("\n") {
                        context.getString(R.string.video_details_list_item, it.name, it.url)
                    }
                    ShareUtils.shareText(context, title, text)
                }
                .setNegativeButton(R.string.share_playlist_with_list) { _, _ ->
                    ShareUtils.shareText(context, title, items.joinToString("\n") { it.url })
                }

            if (hasYoutubeVideos) {
                builder.setNeutralButton(R.string.share_playlist_as_youtube_temp) { _, _ ->
                    YoutubeTempPlaylistHelper.shareUrlsAsTempPlaylist(
                        context,
                        title,
                        items.map { it.serviceId to it.url }
                    )
                }
            }
            builder.show()
        }
    }),
    OPEN_IN_BROWSER(R.string.open_in_browser, singleOnly = true, run = {
        ShareUtils.openUrlInBrowser(context, items.single().url)
    }),
    MARK_AS_WATCHED(R.string.mark_as_watched, visible = {
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.enable_watch_history_key), true) &&
            types.any { !StreamTypeUtil.isLiveStream(it) }
    }, run = {
        val history = HistoryRecordManager(context)
        disposables.add(Flowable.fromIterable(items)
            .filter { !StreamTypeUtil.isLiveStream(it.streamType) }
            .concatMapMaybe { history.markAsWatched(it).onErrorComplete() }
            .subscribe())
    }),
    SHOW_CHANNEL_DETAILS(R.string.show_channel_details, singleOnly = true, run = {
        val item = items.single()
        SparseItemUtil.fetchUploaderUrlIfSparse(context, item.serviceId, item.url, item.uploaderUrl) {
            if (fragment.isAdded) NavigationHelper.openChannelFragment(fragment, item, it)
        }
    }),
    ADD_TO_FILTER_LIST(R.string.add_to_filter_list, run = {
        StreamChannelActions.confirmBlock(context, items)
    }),
    SUBSCRIBE_TO_CHANNEL(R.string.subscribe_to_channel, run = {
        StreamChannelActions.confirmSubscribe(context, items, disposables)
    });

    fun isVisible(target: StreamActionContext): Boolean =
        (!singleOnly || target.size == 1) && visible(target)

    fun execute(target: StreamActionContext): Boolean {
        if (target.size == 0 || !target.fragment.isAdded || !isVisible(target)) return false
        run(target)
        return true
    }
}

/** Preserve online uploader IDs and local database IDs. Convert only when an action needs it. */
class StreamActionContext private constructor(
    val fragment: Fragment,
    val disposables: CompositeDisposable,
    val selectionMode: Boolean,
    private val online: List<StreamInfoItem>?,
    private val local: List<StreamEntity>?
) {
    val context = fragment.requireContext()
    val size = online?.size ?: local!!.size
    val types = online?.asSequence()?.map { it.streamType } ?: local!!.asSequence().map { it.streamType }
    val items by lazy { online ?: local!!.map { it.toStreamInfoItem() } }
    val entities by lazy { local ?: items.map(::StreamEntity) }

    fun withQueue(streams: List<StreamInfoItem> = items, play: (SinglePlayQueue) -> Unit) {
        if (selectionMode) {
            play(SinglePlayQueue(streams, 0))
        } else {
            SparseItemUtil.fetchItemInfoIfSparse(context, streams.single(), play)
        }
    }

    companion object {
        @JvmStatic
        fun single(fragment: Fragment, disposables: CompositeDisposable, item: StreamInfoItem) =
            StreamActionContext(fragment, disposables, false, listOf(item), null)

        @JvmStatic
        fun online(fragment: Fragment, disposables: CompositeDisposable, items: List<StreamInfoItem>) =
            StreamActionContext(fragment, disposables, true, items, null)

        @JvmStatic
        fun local(fragment: Fragment, disposables: CompositeDisposable, streams: List<StreamEntity>) =
            StreamActionContext(fragment, disposables, true, null, streams)
    }
}
