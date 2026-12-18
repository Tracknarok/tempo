package com.cappielloantonio.tempo.ui.fragment;

import android.content.ComponentName;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.SessionToken;

import com.cappielloantonio.tempo.R;
import com.cappielloantonio.tempo.databinding.InnerFragmentPlayerLyricsBinding;
import com.cappielloantonio.tempo.dlna.DlnaMode;
import com.cappielloantonio.tempo.lyrics.LyricsTiming;
import com.cappielloantonio.tempo.service.MediaService;
import com.cappielloantonio.tempo.subsonic.models.Line;
import com.cappielloantonio.tempo.subsonic.models.LyricsList;
import com.cappielloantonio.tempo.subsonic.models.StructuredLyrics;
import com.cappielloantonio.tempo.util.MusicUtil;
import com.cappielloantonio.tempo.viewmodel.PlayerBottomSheetViewModel;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;

@OptIn(markerClass = UnstableApi.class)
public class PlayerLyricsFragment extends Fragment {
    private InnerFragmentPlayerLyricsBinding bind;
    private PlayerBottomSheetViewModel playerBottomSheetViewModel;
    private ListenableFuture<MediaBrowser> mediaBrowserListenableFuture;
    private MediaBrowser mediaBrowser;
    private final Handler syncLyricsHandler = new Handler(Looper.getMainLooper());
    private boolean started;
    private String requestedTrack;
    private StructuredLyrics shownLyrics;
    private int shownLine = -2;
    private boolean wasSyncing;
    private final Runnable syncLyricsRunnable = new Runnable() {
        @Override public void run() {
            if (!started || bind == null || mediaBrowser == null) return;
            requestCurrentLyrics();
            displaySyncedLyrics();
            syncLyricsHandler.postDelayed(this, 250);
        }
    };

    @Override public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container,
                                        Bundle savedInstanceState) {
        bind = InnerFragmentPlayerLyricsBinding.inflate(inflater, container, false);
        playerBottomSheetViewModel = new ViewModelProvider(requireActivity()).get(PlayerBottomSheetViewModel.class);
        bind.syncLyricsTapButton.setOnClickListener(view -> {
            if (!hasTimes(shownLyrics)) {
                android.widget.Toast.makeText(requireContext(), "No timestamps supplied by Navidrome", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            playerBottomSheetViewModel.changeSyncLyricsState();
            displaySyncedLyrics();
        });
        return bind.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        playerBottomSheetViewModel.getLiveLyricsList().observe(getViewLifecycleOwner(), lyrics -> renderPanel());
        playerBottomSheetViewModel.getLiveLyrics().observe(getViewLifecycleOwner(), lyrics -> renderPanel());
        playerBottomSheetViewModel.getLiveDescription().observe(getViewLifecycleOwner(), description -> renderPanel());
    }

    @Override public void onStart() {
        super.onStart();
        started = true;
        final ListenableFuture<MediaBrowser> future = new MediaBrowser.Builder(requireContext(),
                new SessionToken(requireContext(), new ComponentName(requireContext(), MediaService.class))).buildAsync();
        mediaBrowserListenableFuture = future;
        future.addListener(() -> {
            if (future != mediaBrowserListenableFuture || bind == null) return;
            try {
                mediaBrowser = future.get();
                startTicker();
            } catch (Exception ignored) {
                mediaBrowser = null;
            }
        }, command -> syncLyricsHandler.post(command));
    }

    private void startTicker() {
        syncLyricsHandler.removeCallbacks(syncLyricsRunnable);
        if (started && mediaBrowser != null) syncLyricsHandler.post(syncLyricsRunnable);
    }

    private void requestCurrentLyrics() {
        MediaItem current = mediaBrowser.getCurrentMediaItem();
        if (current == null || current.mediaId.isEmpty() || current.mediaId.equals(requestedTrack)) return;
        requestedTrack = current.mediaId;
        if (current.mediaMetadata.extras != null &&
                !com.cappielloantonio.tempo.util.Constants.MEDIA_TYPE_MUSIC.equals(current.mediaMetadata.extras.getString("type"))) {
            playerBottomSheetViewModel.clearLyrics();
            return;
        }
        CharSequence artist = current.mediaMetadata.artist;
        CharSequence title = current.mediaMetadata.title;
        playerBottomSheetViewModel.refreshLyrics(getViewLifecycleOwner(), current.mediaId,
                artist == null ? null : artist.toString(), title == null ? null : title.toString());
    }

    @Override public void onStop() {
        started = false;
        requestedTrack = null;
        syncLyricsHandler.removeCallbacks(syncLyricsRunnable);
        ListenableFuture<MediaBrowser> future = mediaBrowserListenableFuture;
        mediaBrowserListenableFuture = null;
        mediaBrowser = null;
        if (future != null) MediaBrowser.releaseFuture(future);
        super.onStop();
    }

    @Override public void onDestroyView() {
        syncLyricsHandler.removeCallbacks(syncLyricsRunnable);
        bind = null;
        shownLyrics = null;
        super.onDestroyView();
    }

    private static boolean hasTimes(StructuredLyrics lyrics) {
        if (lyrics == null || lyrics.getLine() == null) return false;
        List<Long> starts = new java.util.ArrayList<>();
        for (Line line : lyrics.getLine())
            starts.add(line == null || line.getStart() == null ? null : line.getStart().longValue());
        return LyricsTiming.hasTimestamps(starts, lyrics.getSynced());
    }

    private StructuredLyrics structuredLyrics() {
        LyricsList list = playerBottomSheetViewModel.getLiveLyricsList().getValue();
        if (list == null || list.getStructuredLyrics() == null) return null;
        StructuredLyrics first = null;
        for (StructuredLyrics lyrics : list.getStructuredLyrics()) {
            if (lyrics == null || lyrics.getLine() == null || lyrics.getLine().isEmpty()) continue;
            if (hasTimes(lyrics)) return lyrics;
            if (first == null) first = lyrics;
        }
        return first;
    }

    private static String textOf(Line line) {
        return line == null ? "" : line.getValue().trim();
    }

    private static String plainText(List<Line> lines) {
        StringBuilder text = new StringBuilder();
        for (Line line : lines) text.append(textOf(line)).append("\n");
        return text.toString();
    }

    private void renderPanel() {
        if (bind == null) return;
        shownLyrics = structuredLyrics();
        shownLine = -2;
        String lyrics = playerBottomSheetViewModel.getLiveLyrics().getValue();
        String description = playerBottomSheetViewModel.getLiveDescription().getValue();
        String text = shownLyrics != null ? plainText(shownLyrics.getLine()) :
                lyrics != null && !lyrics.trim().isEmpty() ? MusicUtil.getReadableLyrics(lyrics) :
                description != null && !description.trim().isEmpty() ? MusicUtil.getReadableLyrics(description) : "";
        boolean hasText = !text.trim().isEmpty();
        bind.nowPlayingSongLyricsTextView.setText(text);
        bind.nowPlayingSongLyricsTextView.setVisibility(hasText ? View.VISIBLE : View.GONE);
        bind.emptyDescriptionImageView.setVisibility(hasText ? View.GONE : View.VISIBLE);
        bind.titleEmptyDescriptionLabel.setVisibility(hasText ? View.GONE : View.VISIBLE);
        bind.syncLyricsTapButton.setVisibility(hasText ? View.VISIBLE : View.GONE);
        bind.syncLyricsTapButton.setAlpha(hasTimes(shownLyrics) ? 0.9f : 0.35f);
        bind.syncLyricsTapButton.setContentDescription(hasTimes(shownLyrics) ? "Toggle synchronized scrolling" : "No lyric timestamps");
        bind.syncLyricsTapButton.setOnLongClickListener(view -> {
            int timed = 0;
            if (shownLyrics != null && shownLyrics.getLine() != null)
                for (Line line : shownLyrics.getLine()) if (line != null && line.getStart() != null) timed++;
            android.widget.Toast.makeText(requireContext(), timed + " timestamped lines · "
                    + (hasTimes(shownLyrics) ? "sync available" : "text only"), android.widget.Toast.LENGTH_LONG).show();
            return true;
        });
        bind.nowPlayingSongLyricsSrollView.scrollTo(0, 0);
        displaySyncedLyrics();
    }

    private void displaySyncedLyrics() {
        if (bind == null || mediaBrowser == null || !hasTimes(shownLyrics)) return;
        MediaItem current = mediaBrowser.getCurrentMediaItem();
        if (current == null || !current.mediaId.equals(playerBottomSheetViewModel.getLyricsMediaId())) return;
        // The DLNA clock is the service's measured remote position, not the stopped local player.
        long position = DlnaMode.lyricsPositionMs(current.mediaId, mediaBrowser.getCurrentPosition());
        List<Line> lines = shownLyrics.getLine();
        if (lines == null || lines.isEmpty()) return;
        List<Long> starts = new java.util.ArrayList<>();
        for (Line line : lines)
            starts.add(line == null || line.getStart() == null ? null : line.getStart().longValue());
        int active = LyricsTiming.activeLine(starts, position, shownLyrics.getOffset());
        boolean syncing = playerBottomSheetViewModel.getSyncLyricsState();
        if (active == shownLine && syncing == wasSyncing) return;
        shownLine = active;
        wasSyncing = syncing;

        String text = plainText(lines);
        SpannableString styled = new SpannableString(text);
        if (!text.isEmpty()) styled.setSpan(new ForegroundColorSpan(requireContext().getResources()
                .getColor(R.color.shadowsLyricsTextColor, null)), 0, text.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        int start = 0;
        for (int i = 0; i < active; i++) start += textOf(lines.get(i)).length() + 1;
        if (active >= 0) {
            int end = start + textOf(lines.get(active)).length();
            if (end > start) styled.setSpan(new ForegroundColorSpan(requireContext().getResources()
                    .getColor(R.color.lyricsTextColor, null)), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        bind.nowPlayingSongLyricsTextView.setText(styled);
        if (syncing) {
            final int offset = start;
            final int line = active;
            final StructuredLyrics expected = shownLyrics;
            final android.widget.TextView tv = bind.nowPlayingSongLyricsTextView;
            tv.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (tv.getViewTreeObserver().isAlive()) tv.getViewTreeObserver().removeOnPreDrawListener(this);
                    if (bind == null || shownLyrics != expected || shownLine != line
                            || !playerBottomSheetViewModel.getSyncLyricsState()) return true;
                    Layout layout = tv.getLayout();
                    if (layout != null) {
                        int y = line < 0 ? 0 : layout.getLineTop(layout.getLineForOffset(offset))
                                - bind.nowPlayingSongLyricsSrollView.getHeight() / 2;
                        bind.nowPlayingSongLyricsSrollView.smoothScrollTo(0, Math.max(0, y));
                    }
                    return true;
                }
            });
            tv.invalidate();
        }
    }
}
