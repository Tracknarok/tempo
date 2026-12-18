package com.cappielloantonio.tempo.dlna;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.util.UnstableApi;
import com.cappielloantonio.tempo.App;
import com.cappielloantonio.tempo.subsonic.Subsonic;
import com.cappielloantonio.tempo.util.Constants;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Remote Media3 player. State lives on the service's main looper; synchronous UPnP
 * actions are serialized on one worker. Audio never passes through this player.
 */
@UnstableApi
public final class DlnaPlayer extends SimpleBasePlayer {
    private static final Player.Commands COMMANDS = new Player.Commands.Builder()
            .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
                    Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_RELEASE).build();
    private static final Player.Commands VOLUME_COMMANDS = COMMANDS.buildUpon()
            .addAll(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS).build();
    private static final DeviceInfo DEVICE = new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0).setMaxVolume(100).build();
    private static final class Entry {
        final Object uid = new Object();
        final MediaItem item;
        final long duration;
        Entry(MediaItem item) {
            this.item = item;
            Bundle extras = item.mediaMetadata.extras;
            duration = extras == null ? 0 : Math.max(0, extras.getInt("duration", 0)) * 1000L;
        }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final PowerManager.WakeLock wakeLock;
    private final List<Entry> queue = new ArrayList<>();
    private List<MediaItemData> timeline = new ArrayList<>();
    private final DlnaProgress completion = new DlnaProgress();
    private final DlnaRecovery recovery = new DlnaRecovery();
    private final String baseUrl;
    private final Map<String, String> params;
    private final URL receiverUrl;
    private final boolean mp3;
    private int index;
    private int repeat = Player.REPEAT_MODE_OFF;
    private boolean shuffle;
    private List<Entry> unshuffled;
    private final DlnaListening listening = new DlnaListening();
    private final boolean submitHistory;
    private final boolean prequeueEnabled;
    private int state = Player.STATE_IDLE;
    private int volume = -1;
    private boolean muted;
    private long position;
    private long measuredAt;
    private long duration;
    private long startedAt;
    private boolean wantPlay;
    private boolean pending;
    private boolean observedPlaying;
    private boolean remoteLoaded;
    private boolean released;
    private boolean disconnecting;
    private int failures;
    private volatile long generation;
    // Worker-only receiver and item identity. Never access from the main thread.
    private DlnaClient receiver;
    private Object loaded;
    private String loadedUri;
    private Entry prequeued;
    private String prequeuedUri;
    private Object prequeueAttempted;
    private boolean prequeueUnsupported;
    private boolean workerPlaying;
    private boolean ownsRemote;
    private long lastVolumeQuery;
    private Runnable ticker = this::tick;

    public DlnaPlayer(Context context, int port, boolean mp3) throws Exception {
        super(Looper.getMainLooper());
        Subsonic server = App.getSubsonicClientInstance(false);
        baseUrl = server.getUrl();
        URL parsed = new URL(baseUrl);
        if (!DlnaDialog.isPrivateIpv4(parsed.getHost()) || parsed.getUserInfo() != null
                || !("http".equals(parsed.getProtocol()) || "https".equals(parsed.getProtocol()))
                || port < 1 || port > 65535) throw new IllegalArgumentException("Invalid DLNA address.");
        params = new HashMap<>(server.getParams());
        if (params.containsKey("p") || params.get("t") == null || params.get("s") == null
                || params.get("u") == null) throw new IllegalArgumentException("Disable Legacy authentication.");
        receiverUrl = new URL("http", parsed.getHost(), port, "/");
        this.mp3 = mp3;
        submitHistory = context.getSharedPreferences("dlna_v2", Context.MODE_PRIVATE)
                .getBoolean("submitHistory", false);
        prequeueEnabled = context.getSharedPreferences("dlna_v2", Context.MODE_PRIVATE)
                .getBoolean("prequeue", false);
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TempoDLNA:remote");
        wakeLock.setReferenceCounted(false);
        main.postDelayed(ticker, 1000);
    }

    public static boolean supports(MediaItem item) {
        return item != null && !item.mediaId.isEmpty() && item.mediaMetadata.extras != null
                && Constants.MEDIA_TYPE_MUSIC.equals(item.mediaMetadata.extras.getString("type"));
    }

    private void checkServer() {
        Subsonic current = App.getSubsonicClientInstance(false);
        Map<String, String> auth = current.getParams();
        if (!baseUrl.equals(current.getUrl()) || !java.util.Objects.equals(params.get("u"), auth.get("u"))
                || !java.util.Objects.equals(params.get("t"), auth.get("t"))
                || !java.util.Objects.equals(params.get("s"), auth.get("s"))) {
            throw new IllegalStateException("Server or account changed.");
        }
    }

    private Uri.Builder authenticatedUrl(String endpoint) {
        Uri.Builder uri = Uri.parse(baseUrl + endpoint).buildUpon();
        for (String key : new String[]{"u", "t", "s", "v", "c"})
            if (params.get(key) != null) uri.appendQueryParameter(key, params.get(key));
        return uri;
    }

    private String streamUrl(Entry e) {
        if (!supports(e.item)) throw new IllegalArgumentException("Seuls les morceaux de Navidrome sont pris en charge.");
        Uri.Builder uri = authenticatedUrl("stream");
        uri.appendQueryParameter("id", e.item.mediaId);
        uri.appendQueryParameter("format", mp3 ? "mp3" : "raw");
        return uri.build().toString();
    }

    private String trackMetadata(Entry e, String url) {
        androidx.media3.common.MediaMetadata m = e.item.mediaMetadata;
        Bundle extras = m.extras;
        String coverId = extras.getString("coverArtId");
        String cover = coverId == null || coverId.isEmpty() ? null :
                authenticatedUrl("getCoverArt").appendQueryParameter("id", coverId)
                        .appendQueryParameter("size", "500").build().toString();
        return DlnaMetadata.musicTrack(e.item.mediaId, m.title, m.artist, m.albumTitle,
                cover, url, DlnaMetadata.mimeType(mp3, extras.getString("contentType"),
                        extras.getString("suffix")), e.duration, extras.getInt("track", 0));
    }

    /** Same main-thread clock as the remote player, without another network request. */
    public long lyricsPositionMs(String mediaId, long fallback) {
        Entry e = current();
        return !released && e != null && e.item.mediaId.equals(mediaId) ? positionNow() : fallback;
    }

    private Entry current() { return index >= 0 && index < queue.size() ? queue.get(index) : null; }

    private long positionNow() {
        long p = position;
        if (state == Player.STATE_READY && wantPlay && observedPlaying)
            p += Math.max(0, SystemClock.elapsedRealtime() - measuredAt);
        return duration > 0 ? Math.min(duration, p) : p;
    }

    private void markPosition(long p) {
        position = Math.max(0, duration > 0 ? Math.min(p, duration) : p);
        measuredAt = SystemClock.elapsedRealtime();
    }

    private void rebuildTimeline() {
        List<MediaItemData> data = new ArrayList<>(queue.size());
        for (Entry entry : queue) {
            long length = entry == current() && duration > 0 ? duration : entry.duration;
            data.add(new MediaItemData.Builder(entry.uid).setMediaItem(entry.item)
                    .setMediaMetadata(entry.item.mediaMetadata).setIsSeekable(length > 0)
                    .setDurationUs(length > 0 ? length * 1000 : C.TIME_UNSET).build());
        }
        timeline = data;
    }

    @Override protected State getState() {
        State.Builder b = new State.Builder().setAvailableCommands(volume < 0 ? COMMANDS : VOLUME_COMMANDS)
                .setPlaylist(timeline).setRepeatMode(repeat).setShuffleModeEnabled(shuffle)
                .setPlaybackState(queue.isEmpty() ? Player.STATE_IDLE : state)
                .setPlayWhenReady(wantPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setDeviceInfo(DEVICE).setDeviceVolume(Math.max(0, volume)).setIsDeviceMuted(muted)
                .setContentPositionMs(positionNow());
        if (current() != null) b.setCurrentMediaItemIndex(index);
        return b.build();
    }

    private static ListenableFuture<?> done() { return Futures.immediateFuture(null); }
    private void message(String text) {
        DlnaMode.update(true, disconnecting, text, volume);
    }
    private void updateWakeLock() {
        if (wantPlay && !released && !disconnecting) {
            if (!wakeLock.isHeld()) wakeLock.acquire(10 * 60 * 1000L);
        } else if (wakeLock.isHeld()) wakeLock.release();
    }
    private void publish() {
        updateWakeLock();
        if (!released) invalidateState();
    }
    private void select(int i, long pos) {
        index = queue.isEmpty() ? 0 : Math.max(0, Math.min(i, queue.size() - 1));
        duration = current() == null ? 0 : current().duration;
        observedPlaying = false;
        remoteLoaded = false;
        completion.reset();
        listening.reset();
        markPosition(pos);
        rebuildTimeline();
    }

    private DlnaClient connect() throws Exception {
        if (receiver == null) {
            DlnaClient client = new DlnaClient(receiverUrl, recovery::isAbandoned);
            client.discover();
            receiver = client;
        }
        return receiver;
    }

    private interface Job<T> { T run() throws Exception; }
    private <T> void submit(Job<T> job, Consumer<T> success, Consumer<Exception> error) {
        if (released || recovery.isAbandoned()) return;
        long ticket = ++generation;
        pending = true;
        io.execute(() -> {
            if (ticket != generation || recovery.isAbandoned()) return;
            try {
                T value = job.run();
                main.post(() -> {
                    if (released || ticket != generation || recovery.isAbandoned()) return;
                    pending = false;
                    success.accept(value);
                    publish();
                });
            } catch (Exception e) {
                receiver = null;
                // A failed load cannot be trusted; retry with a fresh URI. Keep the
                // possibility of an active session so an explicit Stop still works.
                workerPlaying = workerPlaying || loaded != null;
                loaded = null;
                loadedUri = null;
                main.post(() -> {
                    if (released || ticket != generation || recovery.isAbandoned()) return;
                    pending = false;
                    error.accept(e);
                    publish();
                });
            }
        });
    }

    private void fail(Exception e) {
        long oldPosition = positionNow();
        wantPlay = false;
        observedPlaying = false;
        state = current() == null ? Player.STATE_IDLE : Player.STATE_READY;
        markPosition(oldPosition);
        completion.reset();
        remoteLoaded = false;
        // Never leak reusable credentials or authenticated URLs in the UI/log.
        if (e instanceof DlnaClient.MusicServerUnavailable) {
            String text = "Music server unavailable. Playback paused.";
            message(text);
            Toast.makeText(App.getContext(), text, Toast.LENGTH_SHORT).show();
        } else message("DLNA: command not confirmed. Retry or return to local playback.");
    }

    private void stopWorker() throws Exception {
        if (ownsRemote) {
            if (prequeued != null) {
                try { connect().nextUri("", ""); } catch (Exception ignored) {}
            }
            connect().stop();
        }
        loaded = null;
        loadedUri = null;
        prequeued = null;
        prequeuedUri = null;
        prequeueAttempted = null;
        workerPlaying = false;
        ownsRemote = false;
    }

    private void reconcile(boolean explicitSeek, boolean stop) {
        recovery.newTransportCommand();
        listening.interrupt();
        Entry e = current();
        final boolean playing = wantPlay && e != null && !stop;
        final long target = positionNow();
        final String url;
        final String metadata;
        try {
            if (e != null && (playing || explicitSeek)) {
                checkServer();
                url = streamUrl(e);
                metadata = trackMetadata(e, url);
            } else {
                url = null;
                metadata = "";
            }
        } catch (Exception ex) {
            fail(ex);
            submit(() -> { stopWorker(); return 0; }, x -> {}, this::fail);
            return;
        }
        if (playing) {
            state = Player.STATE_BUFFERING;
            startedAt = SystemClock.elapsedRealtime();
        }
        observedPlaying = false;
        markPosition(target);
        completion.reset();
        message(playing ? "Jelly Star · connecting…" : "Jelly Star · sending command…");
        submit(() -> {
            if (stop || e == null) { stopWorker(); return false; }
            if (prequeued != null) {
                try { connect().nextUri("", ""); }
                catch (Exception uncertain) {
                    try { stopWorker(); } catch (Exception ignored) {}
                    throw uncertain;
                }
                prequeued = null;
                prequeuedUri = null;
            }
            if (playing || explicitSeek) {
                try {
                    connect().checkMusicServer(new URL(authenticatedUrl("ping")
                            .appendQueryParameter("f", "xml").build().toString()));
                } catch (DlnaClient.MusicServerUnavailable unavailable) {
                    try { stopWorker(); } catch (Exception ignored) { }
                    throw unavailable;
                }
            }
            if (!playing) {
                if (ownsRemote && loaded != e.uid) stopWorker();
                else if (loaded == e.uid) {
                    if (workerPlaying) { connect().pause(); workerPlaying = false; }
                    if (explicitSeek) connect().seek((int) (target / 1000));
                }
                return loaded == e.uid;
            }
            DlnaClient client = connect();
            if (loaded != e.uid) {
                // Assign before load so even a partial network failure can be stopped.
                loaded = e.uid;
                ownsRemote = true;
                workerPlaying = false;
                client.load(url, metadata);
                loadedUri = url;
                prequeueAttempted = null;
                client.play();
                workerPlaying = true;
                if (target > 0) {
                    try { client.seek((int) (target / 1000)); }
                    catch (Exception ignored) { /* renderer may not allow seek during startup */ }
                }
            } else {
                if (!workerPlaying) { client.play(); workerPlaying = true; }
                if (explicitSeek) client.seek((int) (target / 1000));
            }
            return true;
        }, loadedNow -> {
            remoteLoaded = loadedNow;
            failures = 0;
            if (playing) {
                message("Jelly Star · playback requested");
                // Poll actual transport state before announcing READY.
                startedAt = SystemClock.elapsedRealtime();
            } else {
                if (e == null) state = Player.STATE_IDLE;
                else if (!stop) state = Player.STATE_READY;
                message(stop ? "Jelly Star · stopped" : "Jelly Star · paused");
            }
        }, this::fail);
        updateWakeLock();
    }

    private static final class Sample {
        String state;
        long position = -1, duration = -1;
        int volume = -1;
        Boolean muted;
        Entry advanced;
    }

    private Entry upcoming() {
        if (queue.size() < 2 || repeat == Player.REPEAT_MODE_ONE) return null;
        int next = index + 1;
        if (next >= queue.size()) next = repeat == Player.REPEAT_MODE_ALL ? 0 : -1;
        return next < 0 ? null : queue.get(next);
    }

    private void tick() {
        if (released) return;
        updateWakeLock();
        if (!pending && !disconnecting && remoteLoaded && current() != null) {
            Entry polled = current();
            final Entry next = prequeueEnabled && wantPlay ? upcoming() : null;
            String candidateUrl = null, candidateMeta = null;
            if (next != null && supports(next.item)) {
                try { checkServer(); candidateUrl = streamUrl(next); candidateMeta = trackMetadata(next, candidateUrl); }
                catch (Exception ignored) {}
            }
            final String nextUrl = candidateUrl, nextMeta = candidateMeta;
            submit(() -> {
                Sample sample = new Sample();
                DlnaClient c = connect();
                sample.state = c.state();
                DlnaClient.Position p = null;
                try {
                    p = c.positionInfo();
                    sample.position = p.positionMs;
                    sample.duration = p.durationMs;
                } catch (Exception ignored) { }
                if (prequeued != null && p != null && "PLAYING".equals(sample.state)
                        && prequeuedUri.equals(p.trackUri)) {
                    if (next != prequeued) {
                        stopWorker();
                        throw new java.io.IOException("The queued successor changed.");
                    }
                    sample.advanced = prequeued;
                    loaded = prequeued.uid;
                    loadedUri = prequeuedUri;
                    prequeued = null;
                    prequeuedUri = null;
                    prequeueAttempted = null;
                    workerPlaying = true;
                } else {
                    if (prequeued != null && next != prequeued) {
                        try { c.nextUri("", ""); }
                        catch (Exception uncertain) {
                            try { stopWorker(); } catch (Exception ignored) {}
                            throw uncertain;
                        }
                        prequeued = null;
                        prequeuedUri = null;
                    }
                    if ("STOPPED".equals(sample.state) || "NO_MEDIA_PRESENT".equals(sample.state)) {
                        workerPlaying = false;
                        loaded = null;
                    } else if ("PAUSED_PLAYBACK".equals(sample.state)) workerPlaying = false;
                    else if ("PLAYING".equals(sample.state)) {
                        workerPlaying = true;
                        loaded = polled.uid;
                        // Never prequeue without an exact URI echo, or repeatedly on unsupported receivers.
                        if (nextUrl != null && !prequeueUnsupported && prequeueAttempted != polled.uid
                                && p != null && loadedUri != null && loadedUri.equals(p.trackUri)
                                && p.durationMs > 0 && p.positionMs >= 0
                                && p.durationMs - p.positionMs <= 15000 && p.durationMs - p.positionMs >= 2000) {
                            prequeueAttempted = polled.uid;
                            try {
                                c.checkMusicServer(new URL(authenticatedUrl("ping").appendQueryParameter("f", "xml").build().toString()));
                                c.nextUri(nextUrl, nextMeta);
                                prequeued = next;
                                prequeuedUri = nextUrl;
                            } catch (DlnaClient.MusicServerUnavailable unavailable) {
                                try { stopWorker(); } catch (Exception ignored) {}
                                throw unavailable;
                            } catch (Exception unsupported) {
                                // A timeout cannot prove that the Next URI was rejected; clear it or stop.
                                prequeueUnsupported = true;
                                try { c.nextUri("", ""); }
                                catch (Exception ignored) {
                                    // Explicit UPnP action-not-supported leaves no queued URI.
                                    String detail = unsupported.getMessage();
                                    if (detail == null || !(detail.contains("UPnP 401") || detail.contains("refusée : 401"))) {
                                        try { stopWorker(); } catch (Exception ignoredStop) {}
                                        throw unsupported;
                                    }
                                }
                            }
                        }
                    }
                }
                long now = SystemClock.elapsedRealtime();
                if (lastVolumeQuery == 0 || now - lastVolumeQuery > 10000) {
                    lastVolumeQuery = now;
                    try { sample.volume = c.volume(); } catch (Exception ignored) { }
                    try { sample.muted = c.muted(); } catch (Exception ignored) { }
                }
                return sample;
            }, this::applySample, error -> {
                if (error instanceof DlnaClient.MusicServerUnavailable || prequeueEnabled || ++failures >= 2) {
                    remoteLoaded = false;
                    fail(error);
                } else message("Jelly Star · reconnecting");
            });
        }
        main.postDelayed(ticker, wantPlay ? 1000 : 3000);
    }

    private void applySample(Sample sample) {
        failures = 0;
        long now = SystemClock.elapsedRealtime();
        if (sample.advanced != null) {
            int destination = queue.indexOf(sample.advanced);
            if (destination < 0 || upcoming() != sample.advanced) {
                fail(new java.io.IOException("Playlist changed during prequeue."));
                submit(() -> { stopWorker(); return true; }, x -> {}, this::fail);
                return;
            }
            select(destination, Math.max(0, sample.position));
            remoteLoaded = true;
        }
        if (sample.volume >= 0 && sample.volume <= 100) volume = sample.volume;
        if (sample.muted != null) muted = sample.muted;
        if (sample.duration > 0 && Math.abs(sample.duration - duration) > 1000) {
            duration = sample.duration;
            rebuildTimeline();
        }
        if ("PLAYING".equals(sample.state)) {
            long p = sample.position >= 0 ? sample.position : positionNow();
            markPosition(p);
            observedPlaying = true;
            if (wantPlay) {
                state = Player.STATE_READY;
                if (sample.position >= 0) {
                    completion.sample(sample.position, duration, now);
                    Entry entry = current();
                    if (entry != null && submitHistory && supports(entry.item)) {
                        if (listening.sample(sample.position, duration, now)) {
                            try {
                                checkServer();
                                com.cappielloantonio.tempo.service.MediaManager.scrobble(entry.item, true);
                                com.cappielloantonio.tempo.service.MediaManager.saveChronology(entry.item);
                            } catch (Exception ignored) { }
                        }
                    }
                }
                message("Jelly Star · playing");
            } else {
                // An acknowledged Pause may take a poll to become effective.
                state = Player.STATE_READY;
            }
        } else if ("PAUSED_PLAYBACK".equals(sample.state)) {
            markPosition(sample.position >= 0 ? sample.position : positionNow());
            wantPlay = false;
            observedPlaying = false;
            state = Player.STATE_READY;
            completion.reset();
            message("Jelly Star · paused");
        } else if ("STOPPED".equals(sample.state) || "NO_MEDIA_PRESENT".equals(sample.state)) {
            if (wantPlay && completion.ended(now, sample.position, sample.duration)) {
                int next = repeat == Player.REPEAT_MODE_ONE ? index : index + 1;
                if (next >= queue.size() && repeat == Player.REPEAT_MODE_ALL) next = 0;
                if (next < queue.size()) {
                    select(next, 0);
                    reconcile(false, false);
                } else {
                    markPosition(duration > 0 ? duration : positionNow());
                    wantPlay = false;
                    observedPlaying = false;
                    remoteLoaded = false;
                    state = Player.STATE_ENDED;
                    message("Jelly Star · album finished");
                }
            } else if (wantPlay && !observedPlaying && now - startedAt < 12000) {
                state = Player.STATE_BUFFERING;
            } else {
                if (sample.position > 0) markPosition(sample.position);
                wantPlay = false;
                observedPlaying = false;
                remoteLoaded = false;
                state = Player.STATE_READY;
                completion.reset();
                message("Jelly Star · stopped (playback not confirmed or interrupted)");
            }
        } else if (wantPlay) {
            if (state == Player.STATE_READY) {
                markPosition(positionNow());
                observedPlaying = false;
                startedAt = now;
            }
            if (now - startedAt > 15000) fail(new java.io.IOException());
            else state = Player.STATE_BUFFERING;
        }
    }

    @Override protected ListenableFuture<?> handleSetMediaItems(List<MediaItem> items, int startIndex, long startPositionMs) {
        if (disconnecting) return done();
        queue.clear();
        unshuffled = null;
        for (MediaItem item : items) queue.add(new Entry(item));
        select(startIndex == C.INDEX_UNSET ? 0 : startIndex, startPositionMs == C.TIME_UNSET ? 0 : startPositionMs);
        if (shuffle) shuffleRemaining();
        state = Player.STATE_IDLE;
        if (queue.isEmpty()) wantPlay = false;
        reconcile(false, true);
        return done();
    }

    @Override protected ListenableFuture<?> handlePrepare() {
        if (!disconnecting && current() != null) {
            state = Player.STATE_READY;
            if (wantPlay) reconcile(false, false);
        }
        return done();
    }

    @Override protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
        if (disconnecting || current() == null) return done();
        markPosition(positionNow());
        if (playWhenReady && state == Player.STATE_ENDED) select(index, 0);
        wantPlay = playWhenReady;
        if (!playWhenReady) state = Player.STATE_READY;
        reconcile(false, false);
        return done();
    }

    @Override protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
        if (disconnecting || mediaItemIndex == C.INDEX_UNSET || queue.isEmpty()) return done();
        long target = positionMs == C.TIME_UNSET ? 0 : Math.max(0, positionMs);
        if (mediaItemIndex != index) select(mediaItemIndex, target);
        else markPosition(target);
        if (state == Player.STATE_ENDED) state = Player.STATE_READY;
        reconcile(true, false);
        return done();
    }

    @Override protected ListenableFuture<?> handleStop() {
        if (!disconnecting) {
            wantPlay = false;
            state = Player.STATE_IDLE;
            markPosition(0);
            reconcile(false, true);
        }
        return done();
    }

    @Override protected ListenableFuture<?> handleSetRepeatMode(int mode) { repeat = mode; return done(); }

    /** Materialize the upcoming random order in the timeline so native Next and the queue agree. */
    private void shuffleRemaining() {
        unshuffled = new ArrayList<>(queue);
        if (index + 1 < queue.size()) java.util.Collections.shuffle(queue.subList(index + 1, queue.size()));
        rebuildTimeline();
    }

    @Override protected ListenableFuture<?> handleSetShuffleModeEnabled(boolean enabled) {
        if (disconnecting || shuffle == enabled) return done();
        shuffle = enabled;
        if (enabled) shuffleRemaining();
        else if (unshuffled != null) {
            Entry current = current();
            queue.clear();
            queue.addAll(unshuffled);
            if (current != null) index = queue.indexOf(current);
            unshuffled = null;
            rebuildTimeline();
        }
        return done();
    }


    @Override protected ListenableFuture<?> handleAddMediaItems(int at, List<MediaItem> items) {
        if (disconnecting) return done();
        unshuffled = null;
        Entry previous = current();
        int i = at;
        for (MediaItem item : items) queue.add(i++, new Entry(item));
        if (previous != null) index = queue.indexOf(previous);
        else select(0, 0);
        rebuildTimeline();
        return done();
    }

    @Override protected ListenableFuture<?> handleMoveMediaItems(int from, int to, int newIndex) {
        if (disconnecting) return done();
        unshuffled = null;
        Entry previous = current();
        List<Entry> moved = new ArrayList<>(queue.subList(from, to));
        queue.subList(from, to).clear();
        queue.addAll(newIndex, moved);
        if (previous != null) index = queue.indexOf(previous);
        rebuildTimeline();
        return done();
    }

    @Override protected ListenableFuture<?> handleRemoveMediaItems(int from, int to) {
        if (disconnecting) return done();
        unshuffled = null;
        Entry previous = current();
        queue.subList(from, to).clear();
        if (previous != null && queue.contains(previous)) {
            index = queue.indexOf(previous);
            rebuildTimeline();
        } else {
            select(Math.min(from, Math.max(0, queue.size() - 1)), 0);
            if (queue.isEmpty()) { wantPlay = false; state = Player.STATE_IDLE; }
            reconcile(false, queue.isEmpty());
        }
        return done();
    }

    @Override protected ListenableFuture<?> handleReplaceMediaItems(int from, int to, List<MediaItem> items) {
        if (disconnecting) return done();
        unshuffled = null;
        Entry previous = current();
        queue.subList(from, to).clear();
        int at = from;
        for (MediaItem item : items) queue.add(at++, new Entry(item));
        if (previous != null && queue.contains(previous)) {
            index = queue.indexOf(previous);
            rebuildTimeline();
        } else {
            select(Math.min(from, Math.max(0, queue.size() - 1)), 0);
            if (queue.isEmpty()) { wantPlay = false; state = Player.STATE_IDLE; }
            reconcile(false, queue.isEmpty());
        }
        return done();
    }

    public void adjustVolume(int delta) {
        if (released || disconnecting || recovery.isStopFailed()) return;
        // Don't invalidate an in-flight Play/Seek/Stop operation.
        if (pending) { message("Command in progress. Try adjusting the volume again shortly."); return; }
        submit(() -> {
            DlnaClient c = connect();
            c.setVolume(Math.max(0, Math.min(100, c.volume() + delta)));
            return c.volume();
        }, v -> { volume = v; message("Jelly Star · volume " + v + "%"); },
                e -> message("DLNA volume not confirmed."));
    }

    @Override protected ListenableFuture<?> handleSetDeviceVolume(int value, int flags) {
        if (!pending && !released && !disconnecting && !recovery.isStopFailed()) {
            submit(() -> {
                DlnaClient c = connect(); c.setVolume(Math.max(0, Math.min(100, value))); return c.volume();
            }, v -> { volume = v; message("Jelly Star · volume " + v + "%"); },
                    e -> message("DLNA volume not confirmed."));
        }
        return done();
    }
    @Override protected ListenableFuture<?> handleIncreaseDeviceVolume(int flags) { adjustVolume(5); return done(); }
    @Override protected ListenableFuture<?> handleDecreaseDeviceVolume(int flags) { adjustVolume(-5); return done(); }
    @Override protected ListenableFuture<?> handleSetDeviceMuted(boolean muted, int flags) {
        if (!pending && !released && !disconnecting && !recovery.isStopFailed()) {
            submit(() -> {
                DlnaClient c = connect(); c.setMuted(muted); return c.muted();
            }, v -> { this.muted = v; message(v ? "Jelly Star · muted" : "Jelly Star · unmuted"); },
                    e -> message("DLNA mute command not confirmed."));
        }
        return done();
    }

    public void disconnect(Consumer<Boolean> callback) {
        if (disconnecting || released || recovery.isAbandoned()) return;
        markPosition(positionNow());
        recovery.beginStop();
        disconnecting = true;
        wantPlay = false;
        observedPlaying = false;
        completion.reset();
        updateWakeLock();
        message("Stopping remote playback before returning to local…");
        submit(() -> { stopWorker(); return true; }, ok -> {
            remoteLoaded = false;
            recovery.stopConfirmed();
            state = Player.STATE_IDLE;
            callback.accept(true);
        }, error -> {
            disconnecting = false;
            remoteLoaded = false; // no more status polling of an unconfirmed remote session
            recovery.stopFailed();
            fail(error);
            message("Remote stop not confirmed. Retry or force local playback.");
            callback.accept(false);
        });
    }

    /** Explicitly confirmed emergency handoff. No receiver response is required. */
    public boolean abandonImmediately() {
        if (released || recovery.isAbandoned()) return false;
        markPosition(positionNow());
        if (!recovery.abandon()) return false;
        ++generation; // invalidate queued jobs and any completion callback already posted
        pending = false;
        disconnecting = false;
        remoteLoaded = false;
        wantPlay = false;
        observedPlaying = false;
        completion.reset();
        main.removeCallbacks(ticker);
        updateWakeLock();
        return true;
    }

    @Override protected ListenableFuture<?> handleRelease() {
        if (released) return done();
        released = true;
        ++generation;
        main.removeCallbacks(ticker);
        updateWakeLock();
        // An explicitly abandoned session must not issue a delayed Stop to a receiver
        // that might already be serving a new session.
        if (recovery.shouldStopOnRelease()) {
            io.execute(() -> { try { stopWorker(); } catch (Exception ignored) { } });
            io.shutdown();
        } else {
            // Discard pending work and request interruption of the in-flight call.
            // Cancellation is cooperative; a command already sent may complete remotely.
            io.shutdownNow();
        }
        return done();
    }
}
