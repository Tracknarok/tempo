package com.cappielloantonio.tempo.dlna;

public final class DlnaProgressTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(DlnaProgress.timeMs("01:02:03.250") == 3723250, "time parsing");
        check(DlnaProgress.timeMs("NOT_IMPLEMENTED") == -1, "unknown time");
        check(DlnaProgress.timeMs("00:99:00") == -1, "invalid time");
        check(DlnaProgress.timeMs("00:01:02") == 62000, "seconds");
        DlnaProgress p = new DlnaProgress();
        check(!p.ended(1000, 0, 180000), "never advance before confirmed playback");
        p.sample(25000, 180000, 1000);
        check(!p.ended(2000, 0, 180000), "mid-track external stop");
        p.sample(178500, 180000, 10000);
        check(p.ended(11200, 0, 180000), "EOF with position reset");
        check(!p.ended(20000, 0, 180000), "long network outage");
        check(!p.ended(11200, 0, 200000), "different duration");
        p.reset();
        check(!p.ended(11200, 180000, 180000), "manual seek/reset");
        p.sample(1800, 2000, 1000);
        check(p.ended(1200, 0, 2000), "short track");
        p.reset();
        p.sample(100, 2000, 1000);
        check(!p.ended(1100, 0, 2000), "short track immediate stop");
        System.out.println("DLNA position and end detection tests passed");
    }
}
