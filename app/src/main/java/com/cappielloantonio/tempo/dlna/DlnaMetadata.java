package com.cappielloantonio.tempo.dlna;

import java.util.Locale;

/** Builds DIDL-Lite metadata without Android dependencies or I/O. */
final class DlnaMetadata {
    private DlnaMetadata() {}

    static String mimeType(boolean mp3, String original, String suffix) {
        if (mp3) return "audio/mpeg";
        if (original != null && original.matches("audio/[A-Za-z0-9.+_-]+")) return original;
        switch (suffix == null ? "" : suffix.toLowerCase(Locale.ROOT)) {
            case "mp3": return "audio/mpeg";
            case "flac": return "audio/flac";
            case "m4a": case "alac": return "audio/mp4";
            case "aac": return "audio/aac";
            case "wma": return "audio/x-ms-wma";
            case "ogg": case "opus": return "audio/ogg";
            case "wav": return "audio/wav";
            default: return "*";
        }
    }

    private static String esc(CharSequence value) {
        if (value == null) return "";
        // Remove characters forbidden by XML 1.0, including malformed surrogates.
        StringBuilder safe = new StringBuilder();
        value.toString().codePoints().filter(c -> c == 9 || c == 10 || c == 13
                || (c >= 32 && c <= 0xD7FF) || (c >= 0xE000 && c <= 0xFFFD)
                || (c >= 0x10000 && c <= 0x10FFFF)).forEach(safe::appendCodePoint);
        return DlnaClient.escape(safe.toString());
    }

    private static String element(String name, CharSequence value) {
        return value == null || value.length() == 0 ? "" :
                "<" + name + ">" + esc(value) + "</" + name + ">";
    }

    static String musicTrack(String id, CharSequence title, CharSequence artist, CharSequence album,
                             String artwork, String url, String mime, long durationMs, int track) {
        long seconds = Math.max(0, durationMs / 1000);
        String duration = durationMs > 0 ? String.format(Locale.ROOT, " duration=\"%02d:%02d:%02d\"",
                seconds / 3600, seconds / 60 % 60, seconds % 60) : "";
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"" + esc(id) + "\" parentID=\"0\" restricted=\"1\">"
                + "<dc:title>" + esc(title == null || title.length() == 0 ? id : title) + "</dc:title>"
                + element("dc:creator", artist) + element("upnp:artist", artist)
                + element("upnp:album", album) + element("upnp:albumArtURI", artwork)
                + (track > 0 ? element("upnp:originalTrackNumber", Integer.toString(track)) : "")
                + "<upnp:class>object.item.audioItem.musicTrack</upnp:class>"
                + "<res protocolInfo=\"http-get:*:" + esc(mime) + ":*\"" + duration + ">"
                + esc(url) + "</res></item></DIDL-Lite>";
    }
}
