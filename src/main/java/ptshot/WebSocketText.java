package ptshot;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Turns WebSocket messages into the text of a layer: one block per message with a "Client -> Server" or "Server -> Client" heading
 * and the payload (JSON is pretty-printed, binary payloads become a hex dump).
 *
 * <pre>
 * Client -&gt; Server
 * {"action":"subscribe"}
 *
 * Server -&gt; Client
 * {"ok":true}
 * </pre>
 */
final class WebSocketText {
    private WebSocketText() {}

    static final class Frame {
        boolean toServer;
        byte[] payload = new byte[0];
        String time;       // already formatted, may be null; only for listings, the transcript does not show it
        boolean edited;    // the payload is the one the user edited in Burp
    }

    static final int MAX_FRAMES = 500, MAX_TEXT_CHARS = 100_000, MAX_HEX_BYTES = 256;

    /** {@code http(s)://...} as {@code ws(s)://...}; anything else unchanged. */
    static String wsUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.regionMatches(true, 0, "https://", 0, 8)) return "wss://" + u.substring(8);
        if (u.regionMatches(true, 0, "http://", 0, 7)) return "ws://" + u.substring(7);
        return u;
    }

    static String format(List<Frame> frames, boolean pretty) {
        StringBuilder o = new StringBuilder();
        int n = Math.min(frames.size(), MAX_FRAMES);
        for (int i = 0; i < n; i++) {
            Frame f = frames.get(i);
            if (i > 0) o.append("\n\n");
            o.append(f.toServer ? "Client -> Server" : "Server -> Client");
            if (f.edited) o.append("  (edited)");
            o.append('\n').append(payloadText(f.payload, pretty));
        }
        if (frames.size() > n) o.append("\n\n... ").append(frames.size() - n).append(" more message(s) not shown (limit ").append(MAX_FRAMES).append(')');
        return o.toString();
    }

    static String payloadText(byte[] p, boolean pretty) {
        if (p == null || p.length == 0) return "(empty)";
        String text = decode(p);
        if (text == null) return hex(p);
        String t = text.replace("\r\n", "\n").replace('\r', '\n');
        if (pretty) {
            String s = t.trim();
            if (s.length() >= 2 && (s.charAt(0) == '{' && s.charAt(s.length() - 1) == '}' || s.charAt(0) == '[' && s.charAt(s.length() - 1) == ']')) t = Json.prettyView(s);
        }
        if (t.length() > MAX_TEXT_CHARS) t = t.substring(0, MAX_TEXT_CHARS) + "\n... " + (t.length() - MAX_TEXT_CHARS) + " more character(s)";
        return t;
    }

    /** The payload as text if it is valid UTF-8 without control characters (other than tab / newline); null = treat as binary. */
    static String decode(byte[] p) {
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(p)).toString();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < 0x20 && c != '\t' && c != '\n' && c != '\r' || c == 0x7f) return null;
            }
            return s;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static String hex(byte[] p) {
        StringBuilder o = new StringBuilder("[binary, " + p.length + " bytes]");
        int n = Math.min(p.length, MAX_HEX_BYTES);
        for (int off = 0; off < n; off += 16) {
            o.append('\n').append(String.format(Locale.ROOT, "%08x ", off));
            StringBuilder ascii = new StringBuilder();
            for (int i = off; i < off + 16; i++) {
                if (i < n) {
                    int b = p[i] & 0xff;
                    o.append(String.format(Locale.ROOT, " %02x", b));
                    ascii.append(b >= 0x20 && b < 0x7f ? (char) b : '.');
                } else {
                    o.append("   ");
                }
            }
            o.append("  |").append(ascii).append('|');
        }
        if (p.length > n) o.append("\n... ").append(p.length - n).append(" more byte(s)");
        return o.toString();
    }

    /** "HH:mm:ss.SSS" of a time, or null. */
    static String clock(java.time.ZonedDateTime t) {
        return t == null ? null : t.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT));
    }
}
