package com.cappielloantonio.tempo.dlna;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Bounded, user-triggered SSDP discovery; only the configured Navidrome host is eligible. */
final class DlnaDiscovery {
    static URL location(String message, String host) {
        if (!message.startsWith("HTTP/1.1 200") && !message.startsWith("HTTP/1.0 200")) return null;
        for (String line : message.split("\\r?\\n")) {
            int colon = line.indexOf(':');
            if (colon < 0 || !line.substring(0, colon).trim().equalsIgnoreCase("LOCATION")) continue;
            try {
                URL url = new URL(line.substring(colon + 1).trim());
                if ("http".equals(url.getProtocol()) && host.equals(url.getHost())
                        && url.getUserInfo() == null && url.getPort() > 0 && url.getPort() <= 65535)
                    return url;
            } catch (Exception ignored) {}
        }
        return null;
    }
    static int findPort(String host, int manual) throws Exception {
        Set<Integer> ports = new LinkedHashSet<>();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        try (DatagramSocket socket = new DatagramSocket()) {
            String request = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\n"
                    + "MAN: \"ssdp:discover\"\r\nMX: 1\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
            byte[] data = request.getBytes(StandardCharsets.US_ASCII);
            socket.send(new DatagramPacket(data, data.length, InetAddress.getByName("239.255.255.250"), 1900));
            while (System.nanoTime() < end && ports.size() < 4) {
                socket.setSoTimeout(350);
                byte[] buffer = new byte[4096];
                DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                try { socket.receive(reply); } catch (SocketTimeoutException ignored) { continue; }
                if (!host.equals(reply.getAddress().getHostAddress())) continue;
                URL url = location(new String(buffer, 0, reply.getLength(), StandardCharsets.US_ASCII), host);
                if (url != null) ports.add(url.getPort());
            }
        } catch (Exception ignored) {}
        // AirReceiver exposes its descriptor at /. Verify the actual URL Tempo will use.
        ports.add(manual);
        ports.add(3500);
        for (int port : ports) {
            if (Thread.currentThread().isInterrupted()) break;
            if (port < 1 || port > 65535) continue;
            try {
                DlnaClient c = new DlnaClient(new URL("http", host, port, "/"));
                c.discover();
                return port;
            } catch (Exception ignored) {}
        }
        return -1;
    }
}
