package com.cappielloantonio.tempo.dlna;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.concurrent.atomic.AtomicReference;

/** Run on a desktop JDK; no Android runtime or credentials required. */
public class DlnaClientTest {
    static final String AV = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    static final String BASE_DESC = "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>"
            + "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
            + "<friendlyName>Mock Jelly Star</friendlyName><serviceList>"
            + "<service><serviceType>" + AV + "</serviceType><controlURL>/av</controlURL></service>"
            + "<service><serviceType>" + RC + "</serviceType><controlURL>/rc</controlURL></service>"
            + "</serviceList></device></root>";
    static void require(boolean passed) { if (!passed) throw new AssertionError(); }
    static void response(com.sun.net.httpserver.HttpExchange ex, int code, String xml) throws IOException {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, bytes.length);
        try(OutputStream out = ex.getResponseBody()) { out.write(bytes); }
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> description = new AtomicReference<>(BASE_DESC);
        AtomicReference<String> action = new AtomicReference<>("");
        AtomicReference<String> body = new AtomicReference<>("");
        AtomicReference<Integer> error = new AtomicReference<>(200);
        server.createContext("/", ex -> response(ex, 200, description.get()));
        for (String endpoint : new String[]{"/av", "/rc"}) {
            server.createContext(endpoint, ex -> {
                require(ex.getRequestMethod().equals("POST"));
                action.set(ex.getRequestHeaders().getFirst("SOAPAction"));
                body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String data = action.get().contains("GetTransportInfo") ? "<CurrentTransportState>PLAYING</CurrentTransportState>" :
                        action.get().contains("GetVolume") ? "<CurrentVolume>42</CurrentVolume>" :
                        action.get().contains("GetPositionInfo") ? "<RelTime>00:00:12</RelTime><TrackDuration>00:03:00</TrackDuration>" : "";
                if (error.get() != 200) data = "<Fault><errorCode>701</errorCode></Fault>";
                response(ex, error.get(), "<Envelope><Body>" + data + "</Body></Envelope>");
            });
        }
        server.start();
        try {
            DlnaClient client = new DlnaClient(new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/"));
            require(client.discover().equals("Mock Jelly Star"));
            client.load("http://192.0.2.10:4533/rest/stream?id=123&t=abc&s=xyz");
            require(action.get().equals("\"" + AV + "#SetAVTransportURI\""));
            require(body.get().contains("id=123&amp;t=abc&amp;s=xyz"));
            client.play();
            require(action.get().endsWith("#Play\""));
            client.pause();
            require(action.get().endsWith("#Pause\""));
            client.stop();
            require(action.get().endsWith("#Stop\""));
            require(client.state().equals("PLAYING"));
            require(client.position().equals("00:00:12 / 00:03:00"));
            require(client.volume() == 42);
            client.setVolume(47);
            require(body.get().contains("<DesiredVolume>47</DesiredVolume>"));
            client.seek(67);
            require(body.get().contains("<Target>00:01:07</Target>"));
            error.set(500);
            try { client.play(); throw new AssertionError("SOAP fault accepted"); }
            catch (IOException e) { require(e.getMessage().contains("UPnP 701")); }
            description.set(BASE_DESC.replace("/av", "http://192.0.2.1:3500/av"));
            try { client.discover(); throw new AssertionError("foreign control endpoint accepted"); }
            catch (IOException expected) { }
            description.set("<!DOCTYPE root [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><root>&x;</root>");
            try { client.discover(); throw new AssertionError("DTD accepted"); }
            catch (IOException expected) { }
            System.out.println("PASS: discovery, stream XML, transport, status, position, volume, seek, SOAP error and unsafe XML/endpoints.");
        } finally { server.stop(0); }
    }
}
