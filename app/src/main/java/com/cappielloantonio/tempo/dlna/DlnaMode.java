package com.cappielloantonio.tempo.dlna;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

/** In-process UI bridge. The actual player and its network work belong to MediaService. */
public final class DlnaMode {
    public interface Controller {
        void enable(int port, boolean mp3);
        void disable();
        void forceDisable();
        void volume(int delta);
        default long lyricsPositionMs(String mediaId, long fallback) { return fallback; }
    }

    public static final class Status {
        public final boolean active;
        public final boolean switching;
        public final String message;
        public final int volume;
        Status(boolean active, boolean switching, String message, int volume) {
            this.active = active;
            this.switching = switching;
            this.message = message;
            this.volume = volume;
        }
    }

    private static Controller controller;
    private static final MutableLiveData<Status> status = new MutableLiveData<>(
            new Status(false, false, "Local playback", -1));
    private DlnaMode() { }
    public static LiveData<Status> observe() { return status; }
    public static Status current() { return status.getValue(); }
    public static void attach(Controller c) { controller = c; update(false, false, "Local playback", -1); }
    public static void detach(Controller c) {
        if (controller == c) { controller = null; update(false, false, "Player stopped", -1); }
    }
    public static void update(boolean active, boolean switching, String message, int volume) {
        status.setValue(new Status(active, switching, message, volume));
    }
    public static void enable(int port, boolean mp3) {
        if (controller != null) controller.enable(port, mp3);
        else update(false, false, "Play a song in Tempo first.", -1);
    }
    public static void disable() { if (controller != null) controller.disable(); }
    public static void forceDisable() {
        // The service owns the actual DLNA mode; no transport-status gate here.
        if (controller != null) controller.forceDisable();
    }
    public static long lyricsPositionMs(String mediaId, long fallback) {
        return controller == null ? fallback : controller.lyricsPositionMs(mediaId, fallback);
    }
    public static void volume(int delta) { if (controller != null) controller.volume(delta); }
}
