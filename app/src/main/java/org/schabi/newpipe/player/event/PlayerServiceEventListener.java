package org.schabi.newpipe.player.event;

public interface PlayerServiceEventListener extends PlayerEventListener {
    void onFullscreenStateChanged(boolean fullscreen);

    void hideSystemUiIfNeeded();
}
