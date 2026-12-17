package com.cappielloantonio.tempo.dlna;

/** Main-thread policy; abandonment can also be checked by the network worker. */
final class DlnaRecovery {
    private enum Phase { NORMAL, STOPPING, STOP_FAILED, ABANDONED }
    private volatile Phase phase = Phase.NORMAL;

    void beginStop() { if (!isAbandoned()) phase = Phase.STOPPING; }
    void stopConfirmed() { if (!isAbandoned()) phase = Phase.NORMAL; }
    void stopFailed() { if (phase == Phase.STOPPING) phase = Phase.STOP_FAILED; }
    void newTransportCommand() {
        if (phase == Phase.STOP_FAILED) phase = Phase.NORMAL;
    }
    boolean isStopFailed() { return phase == Phase.STOP_FAILED; }
    boolean isAbandoned() { return phase == Phase.ABANDONED; }

    /** Caller has already obtained explicit user consent. Never wait for the renderer. */
    boolean abandon() {
        if (isAbandoned()) return false;
        phase = Phase.ABANDONED;
        return true;
    }
    boolean shouldStopOnRelease() { return !isAbandoned(); }
}
