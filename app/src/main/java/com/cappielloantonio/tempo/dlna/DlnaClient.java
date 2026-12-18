package com.cappielloantonio.tempo.dlna;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BooleanSupplier;

/** Minimal, synchronous UPnP controller. Call only from a worker thread. */
public final class DlnaClient {
    private static final String AV = "urn:schemas-upnp-org:service:AVTransport:1";
    private static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    private final URL description;
    private final BooleanSupplier cancelled;
    private URL avControl;
    private URL rcControl;
    private String name;

    public DlnaClient(URL description) { this(description, () -> false); }
    DlnaClient(URL description, BooleanSupplier cancelled) {
        this.description = description;
        this.cancelled = cancelled;
    }

    private void checkCancelled() throws java.io.InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new java.io.InterruptedIOException("Session DLNA abandonnée.");
    }

    public String discover() throws Exception {
        Document doc = xml(request(description, null, null));
        if (!"urn:schemas-upnp-org:device:MediaRenderer:1".equals(value(doc, "deviceType"))) {
            throw new IOException("Le service n'est pas un MediaRenderer DLNA.");
        }
        name = value(doc, "friendlyName");
        avControl = control(doc, AV);
        rcControl = control(doc, RC);
        if (avControl == null) throw new IOException("Service AVTransport absent.");
        return name.isEmpty() ? "Récepteur DLNA" : name;
    }

    private URL control(Document doc, String type) throws Exception {
        NodeList services = doc.getElementsByTagNameNS("*", "service");
        for (int i = 0; i < services.getLength(); i++) {
            Element service = (Element) services.item(i);
            if (!type.equals(value(service, "serviceType"))) continue;
            URL endpoint = new URL(description, value(service, "controlURL"));
            if (!description.getProtocol().equals(endpoint.getProtocol())
                    || !description.getHost().equals(endpoint.getHost())
                    || description.getPort() != endpoint.getPort()
                    || endpoint.getUserInfo() != null) {
                throw new IOException("Adresse de commande DLNA inattendue.");
            }
            return endpoint;
        }
        return null;
    }

    static final class MusicServerUnavailable extends IOException {
        MusicServerUnavailable() { super("Music server unavailable."); }
    }

    /** Check the source, not just the renderer, before requesting playback. */
    void checkMusicServer(URL ping) throws MusicServerUnavailable {
        try {
            Element root = xml(request(ping, null, null)).getDocumentElement();
            if (!"subsonic-response".equals(root.getLocalName())
                    || !"ok".equals(root.getAttribute("status"))) {
                throw new IOException("Subsonic ping failed.");
            }
        } catch (Exception e) {
            // Do not expose authenticated URLs or credentials in error messages.
            throw new MusicServerUnavailable();
        }
    }

    public void load(String url) throws Exception {
        load(url, "");
    }

    /** DIDL-Lite is an XML string inside a SOAP XML string, so escape both levels. */
    public void load(String url, String metadata) throws Exception {
        soap(avControl, AV, "SetAVTransportURI",
                "<CurrentURI>" + escape(url) + "</CurrentURI><CurrentURIMetaData>"
                        + escape(metadata) + "</CurrentURIMetaData>");
    }

    /** Optional AVTransport operation. Never retry automatically on an uncertain response. */
    public void nextUri(String url, String metadata) throws Exception {
        soap(avControl, AV, "SetNextAVTransportURI",
                "<NextURI>" + escape(url) + "</NextURI><NextURIMetaData>"
                        + escape(metadata) + "</NextURIMetaData>");
    }

    public void play() throws Exception { soap(avControl, AV, "Play", "<Speed>1</Speed>"); }
    public void pause() throws Exception { soap(avControl, AV, "Pause", ""); }
    public void stop() throws Exception { soap(avControl, AV, "Stop", ""); }
    public String state() throws Exception {
        return value(xml(soap(avControl, AV, "GetTransportInfo", "")), "CurrentTransportState");
    }
    public static final class Position {
        public final long positionMs;
        public final long durationMs;
        public final String positionText;
        public final String durationText;
        public final String trackUri;
        Position(String position, String duration, String trackUri) {
            this.trackUri = trackUri;
            positionText = position;
            durationText = duration;
            positionMs = DlnaProgress.timeMs(position);
            durationMs = DlnaProgress.timeMs(duration);
        }
    }

    public Position positionInfo() throws Exception {
        Document doc = xml(soap(avControl, AV, "GetPositionInfo", ""));
        return new Position(value(doc, "RelTime"), value(doc, "TrackDuration"), value(doc, "TrackURI"));
    }

    public String position() throws Exception {
        Position p = positionInfo();
        return p.positionText + " / " + p.durationText;
    }
    public int volume() throws Exception {
        return Integer.parseInt(value(xml(soap(rcControl, RC, "GetVolume",
                "<Channel>Master</Channel>")), "CurrentVolume"));
    }
    public void setVolume(int volume) throws Exception {
        if (volume < 0 || volume > 100) throw new IllegalArgumentException("Volume hors limites.");
        soap(rcControl, RC, "SetVolume", "<Channel>Master</Channel><DesiredVolume>"
                + volume + "</DesiredVolume>");
    }
    public boolean muted() throws Exception {
        String mute = value(xml(soap(rcControl, RC, "GetMute", "<Channel>Master</Channel>")), "CurrentMute");
        if ("1".equals(mute) || "true".equalsIgnoreCase(mute)) return true;
        if ("0".equals(mute) || "false".equalsIgnoreCase(mute)) return false;
        throw new IOException("État muet DLNA inconnu.");
    }
    public void setMuted(boolean muted) throws Exception {
        soap(rcControl, RC, "SetMute", "<Channel>Master</Channel><DesiredMute>"
                + (muted ? "1" : "0") + "</DesiredMute>");
    }
    public void seek(int seconds) throws Exception {
        if (seconds < 0) throw new IllegalArgumentException("Position invalide.");
        String time = String.format(Locale.US, "%02d:%02d:%02d",
                seconds / 3600, seconds / 60 % 60, seconds % 60);
        soap(avControl, AV, "Seek", "<Unit>REL_TIME</Unit><Target>" + time + "</Target>");
    }

    private byte[] soap(URL url, String type, String action, String args) throws Exception {
        if (url == null) throw new IOException("Service " + action + " indisponible.");
        String body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                + "<u:" + action + " xmlns:u=\"" + type + "\"><InstanceID>0</InstanceID>"
                + args + "</u:" + action + "></s:Body></s:Envelope>";
        byte[] response = request(url, type + "#" + action, body);
        Document doc = xml(response);
        if (doc.getElementsByTagNameNS("*", "Fault").getLength() > 0) {
            throw new IOException("Commande DLNA refusée : " + value(doc, "errorCode"));
        }
        return response;
    }

    private byte[] request(URL url, String action, String body) throws Exception {
        checkCancelled();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
        conn.setConnectTimeout(4000);
        conn.setReadTimeout(6000);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        try {
            if (body != null) {
                byte[] data = body.getBytes(StandardCharsets.UTF_8);
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
                conn.setRequestProperty("SOAPAction", "\"" + action + "\"");
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(data.length);
                checkCancelled();
                try (OutputStream out = conn.getOutputStream()) {
                    checkCancelled();
                    out.write(data);
                }
            }
            checkCancelled();
            int code = conn.getResponseCode();
            checkCancelled();
            if (code < 200 || code >= 300) {
                String detail = "";
                try (InputStream err = conn.getErrorStream()) {
                    if (err != null) {
                        String upnp = value(xml(read(err)), "errorCode");
                        if (upnp.matches("[0-9]{1,5}")) detail = " / UPnP " + upnp;
                    }
                } catch (Exception ignored) { }
                throw new IOException("Réponse DLNA HTTP " + code + detail);
            }
            try (InputStream in = conn.getInputStream()) {
                byte[] response = read(in);
                checkCancelled();
                return response;
            }
        } finally { conn.disconnect(); }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > 1024 * 1024) throw new IOException("Réponse XML trop volumineuse.");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Document xml(byte[] bytes) throws Exception {
        // Require UTF-8/ASCII; no DTD or external entities in DLNA documents.
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.indexOf('\0') >= 0 || text.contains("<!DOCTYPE") || text.contains("<!ENTITY"))
            throw new IOException("XML DLNA non autorisé.");
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setExpandEntityReferences(false);
        javax.xml.parsers.DocumentBuilder builder = f.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> { throw new org.xml.sax.SAXException("Entité externe refusée"); });
        org.xml.sax.InputSource source = new org.xml.sax.InputSource(new java.io.StringReader(text));
        return builder.parse(source);
    }

    private static String value(org.w3c.dom.Node node, String tag) {
        NodeList list = node instanceof Document
                ? ((Document) node).getElementsByTagNameNS("*", tag)
                : ((Element) node).getElementsByTagNameNS("*", tag);
        return list.getLength() == 0 ? "" : list.item(0).getTextContent().trim();
    }

    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
