package com.cappielloantonio.tempo.dlna;

/** Count observed playback, never time skipped by seeks. One submission per playback instance. */
final class DlnaListening {
    private long position = -1, sampleAt, listened;
    private boolean submitted;
    void reset() { position = -1; sampleAt = listened = 0; submitted = false; }
    void interrupt() { position = -1; }
    boolean sample(long current, long duration, long now) {
        if (position >= 0) {
            long delta = current - position, elapsed = now - sampleAt;
            if (elapsed > 0 && elapsed <= 5000 && delta >= 0 && delta <= elapsed + 1500)
                listened += Math.min(delta, elapsed);
        }
        position = current;
        sampleAt = now;
        if (submitted || duration < 30000 || listened < Math.min(duration / 2, 240000)) return false;
        submitted = true;
        return true;
    }
}
