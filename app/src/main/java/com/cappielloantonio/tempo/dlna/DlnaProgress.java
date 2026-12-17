package com.cappielloantonio.tempo.dlna;

/** Conservative end detection: never advance on a mid-track stop or unconfirmed Play. */
final class DlnaProgress {
    private long position = -1;
    private long duration = -1;
    private long sampledAt;
    private boolean playing;

    void reset() { position = duration = -1; sampledAt = 0; playing = false; }

    void sample(long pos, long dur, long now) {
        if (pos < 0 || dur <= 0) return;
        position = Math.min(pos, dur);
        duration = dur;
        sampledAt = now;
        playing = true;
    }

    boolean ended(long now, long reportedPosition, long reportedDuration) {
        if (!playing || position < 0 || duration <= 0) return false;
        long elapsed = Math.max(0, now - sampledAt);
        // Only accept recent samples. A receiver may reset its position to zero at EOF.
        if (elapsed > 5000) return false;
        long tolerance = Math.min(2500, Math.max(250, duration / 10));
        long positionOnStop = Math.max(position, reportedPosition);
        // Estimate only over the recent polling interval, not a long outage.
        return positionOnStop + Math.min(elapsed, 1800) >= duration - tolerance
                && (reportedDuration <= 0 || Math.abs(reportedDuration - duration) <= 3000);
    }

    static long timeMs(String value) {
        if (value == null || !value.matches("[0-9]+:[0-5][0-9]:[0-5][0-9](\\.[0-9]+)?")) return -1;
        try {
            String[] parts = value.split(":");
            long hours = Long.parseLong(parts[0]);
            if (hours > 10000) return -1;
            return hours * 3600000L + Long.parseLong(parts[1]) * 60000L
                    + (long) (Double.parseDouble(parts[2]) * 1000);
        } catch (NumberFormatException e) { return -1; }
    }
}
