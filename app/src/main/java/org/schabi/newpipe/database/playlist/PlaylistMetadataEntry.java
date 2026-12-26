package org.schabi.newpipe.database.playlist;

import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Ignore;

import static org.schabi.newpipe.database.playlist.model.PlaylistEntity.PLAYLIST_DISPLAY_INDEX;
import static org.schabi.newpipe.database.playlist.model.PlaylistEntity.PLAYLIST_ID;
import static org.schabi.newpipe.database.playlist.model.PlaylistEntity.PLAYLIST_NAME;
import static org.schabi.newpipe.database.playlist.model.PlaylistEntity.PLAYLIST_THUMBNAIL_URL;

public class PlaylistMetadataEntry implements PlaylistLocalItem {
    public static final String PLAYLIST_STREAM_COUNT = "streamCount";
    public static final String PLAYLIST_WATCHED_STREAM_COUNT = "watchedStreamCount";

    @ColumnInfo(name = PLAYLIST_ID)
    public final long uid;
    @ColumnInfo(name = PLAYLIST_NAME)
    public final String name;
    @ColumnInfo(name = PLAYLIST_THUMBNAIL_URL)
    public final String thumbnailUrl;
    @ColumnInfo(name = PLAYLIST_DISPLAY_INDEX)
    public long displayIndex;
    @ColumnInfo(name = PLAYLIST_STREAM_COUNT)
    public final long streamCount;
    @ColumnInfo(name = PLAYLIST_WATCHED_STREAM_COUNT, defaultValue = "0")
    public final long watchedStreamCount;

    @Ignore
    public PlaylistMetadataEntry(final long uid, final String name, final String thumbnailUrl,
                                 final long displayIndex, final long streamCount) {
        this(uid, name, thumbnailUrl, displayIndex, streamCount, 0);
    }

    public PlaylistMetadataEntry(final long uid, final String name, final String thumbnailUrl,
                                 final long displayIndex, final long streamCount,
                                 final long watchedStreamCount) {
        this.uid = uid;
        this.name = name;
        this.thumbnailUrl = thumbnailUrl;
        this.displayIndex = displayIndex;
        this.streamCount = streamCount;
        this.watchedStreamCount = watchedStreamCount;
    }

    @Override
    public LocalItemType getLocalItemType() {
        return LocalItemType.PLAYLIST_LOCAL_ITEM;
    }

    @Override
    public String getOrderingName() {
        return name;
    }

    @Override
    public long getDisplayIndex() {
        return displayIndex;
    }
    @Nullable
    @Override
    public String getThumbnailUrl() {
        return thumbnailUrl;
    }
}
