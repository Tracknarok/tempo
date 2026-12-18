package com.cappielloantonio.tempo.lyrics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Java timing helper. OpenSubsonic and LRC offsets both advance positive values. */
public final class LyricsTiming {
    private static final Pattern TIME = Pattern.compile("\\[(\\d{1,5}):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET = Pattern.compile("(?im)^\\s*\\[offset:([+-]?\\d+)\\]\\s*$");
    private LyricsTiming() {}
    public static final class Cue {
        public final long ms;
        public final String text;
        Cue(long ms, String text) { this.ms = ms; this.text = text; }
    }
    public static boolean hasTimestamps(List<Long> starts, boolean synced) {
        Long first = null;
        for (Long t : starts) {
            if (t == null || t < 0) continue;
            if (first == null) first = t;
            else if (!first.equals(t)) return true;
        }
        return synced && first != null;
    }
    public static int activeLine(List<Long> starts, long position, long offset) {
        int active = -1;
        long best = Long.MIN_VALUE;
        long now = Math.max(0, position) + offset;
        for (int i = 0; i < starts.size(); i++) {
            Long start = starts.get(i);
            if (start != null && start >= 0 && start <= now && start >= best) {
                best = start;
                active = i;
            }
        }
        return active;
    }
    public static List<Cue> parse(String text) {
        if (text == null) return Collections.emptyList();
        text = text.replace("&#xA;", "\n").replace("&#10;", "\n").replace("\uFEFF", "");
        long offset = 0;
        Matcher off = OFFSET.matcher(text);
        if (off.find()) try { offset = Integer.parseInt(off.group(1)); } catch (NumberFormatException ignored) {}
        List<Cue> cues = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            Matcher m = TIME.matcher(line.trim());
            int end = 0;
            List<Long> times = new ArrayList<>();
            while (m.find() && m.start() == end) {
                end = m.end();
                long sec = Long.parseLong(m.group(2));
                if (sec >= 60) continue;
                String fraction = m.group(3);
                long millis = fraction == null ? 0 : Integer.parseInt((fraction + "000").substring(0, 3));
                times.add(Long.parseLong(m.group(1)) * 60000 + sec * 1000 + millis);
            }
            if (!times.isEmpty()) {
                String value = line.trim().substring(end).trim();
                for (long time : times) cues.add(new Cue(Math.max(0, time - offset), value));
            }
        }
        cues.sort(Comparator.comparingLong(c -> c.ms));
        return cues;
    }
}
