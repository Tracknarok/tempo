package com.cappielloantonio.tempo.dlna;

import com.cappielloantonio.tempo.lyrics.LyricsTiming;
import java.util.Arrays;
import java.util.List;

public final class DlnaV25Test {
    private static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        List<LyricsTiming.Cue> cues = LyricsTiming.parse("[offset:100]\n[00:02.30][00:04.050]Test A\n[00:00.500]Test B");
        require(cues.size() == 3 && cues.get(0).ms == 400 && cues.get(1).ms == 2200 && cues.get(2).ms == 3950);
        require(cues.get(2).text.equals("Test A"));
        require(LyricsTiming.parse("Plain text").isEmpty());
        require(LyricsTiming.parse("[00:02.00]A&#xA;[00:03.00]B").size() == 2);
        require(!LyricsTiming.hasTimestamps(Arrays.asList(0L, 0L), false));
        require(LyricsTiming.hasTimestamps(Arrays.asList(0L, 2500L), false));
        require(LyricsTiming.activeLine(Arrays.asList(0L, null, 2000L), 1800, 200) == 2);
        require(LyricsTiming.activeLine(Arrays.asList(500L, 1000L), 300, 0) == -1);
        require(LyricsTiming.activeLine(Arrays.asList(0L, 2000L), 1000, 0) == 0);
        require(DlnaDiscovery.location("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.84.100:3500/\r\n", "192.168.84.100").getPort() == 3500);
        require(DlnaDiscovery.location("HTTP/1.1 200 OK\r\nLOCATION: http://192.168.84.200:3500/\r\n", "192.168.84.100") == null);
        require(DlnaDiscovery.location("HTTP/1.1 200 OK\r\nLOCATION: http://user@192.168.84.100:3500/\r\n", "192.168.84.100") == null);
        DlnaListening listening = new DlnaListening();
        for (int i=0; i<10; i++) require(!listening.sample(i*1000L, 40000, i*1000L));
        listening.interrupt();
        require(!listening.sample(30000, 40000, 10000));
        for (int i=11; i<21; i++) require(!listening.sample(30000+(i-10)*1000L, 40000, i*1000L));
        require(listening.sample(41000, 40000, 21000));
        require(!listening.sample(42000, 40000, 22000));
        listening.reset();
        require(!listening.sample(39000, 40000, 23000));
        System.out.println("PASS: structured timestamps, LRC/offsets, seek-aware scrobble and same-host discovery.");
    }
}
