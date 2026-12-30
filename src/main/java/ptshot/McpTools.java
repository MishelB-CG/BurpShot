package ptshot;

import ptshot.McpJson.Args;
import ptshot.McpJson.Result;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ptshot.McpJson.*;

/**
 * The tools an AI agent can call over MCP. All handlers run on the Swing thread (the server hops there), so they may touch the model
 * and the panels directly. Every edit goes through {@link CapturePanel#agent} so it is one undo step the user can see and revert.
 */
final class McpTools {
    /** What the tools need from Burp itself (proxy history); implemented by the extension. */
    interface Host {
        /** Number of items in the Proxy history. */
        int historySize();

        /** Items {@code from..from+count-1} of the Proxy history (0 = oldest) whose URL matches {@code urlRegex} (null = all). */
        List<HistoryItem> history(int from, int count, String urlRegex);

        /** One item by absolute index, or null. */
        HistoryItem historyItem(int index);

        /** Number of messages in the Proxy WebSocket history. */
        default int webSocketSize() {
            return 0;
        }

        /** WebSocket messages {@code from..from+count-1} (0 = oldest) whose upgrade URL matches {@code urlRegex} (null = all); payloads are not loaded. */
        default List<WsItem> webSocketHistory(int from, int count, String urlRegex) {
            return new java.util.ArrayList<>();
        }

        /** One WebSocket message by absolute index with its payload, or null. */
        default WsItem webSocketItem(int index) {
            return null;
        }

        /** How many items the last {@link #history} call left out because their host is not allowed (0 when nothing is held back). */
        default int hiddenInLastListing() {
            return 0;
        }
    }

    static final class HistoryItem {
        int index;
        String method, url, status, mime;
        String request, response; // as text, response body decompressed; null if not loaded / none
    }

    /** One Proxy WebSocket history message as plain data. */
    static final class WsItem {
        int index, length;
        String url, time, preview;
        boolean toServer, edited;
        byte[] payload; // only when loaded with webSocketItem
    }

    interface Handler {
        /** Returns a String, Map, List or {@link Result}. */
        Object call(Args a) throws Exception;
    }

    static final class Tool {
        final String name, description;
        final Map<String, Object> schema;
        final boolean readOnly;
        final Handler handler;

        Tool(String name, String description, boolean readOnly, Map<String, Object> schema, Handler handler) {
            this.name = name;
            this.description = description;
            this.readOnly = readOnly;
            this.schema = schema;
            this.handler = handler;
        }
    }

    static final int MAX_TEXT = 5_000_000, MAX_LAYERS = 500;
    static final Map<String, Object> CAPTURE = str("Capture id or tab title (see list_captures). Default: the capture selected in BurpShot.");
    static final Map<String, Object> LAYER = integer("0-based layer index (see get_capture). Default: the layer selected in BurpShot.");
    static final Map<String, Object> POSITION = integer("Where to insert the layer in the layer list (0 = first). Default: at the end.");

    final MainPanel panel;
    final Host host;
    final List<Tool> tools = new ArrayList<>();

    McpTools(MainPanel panel, Host host) {
        this.panel = panel;
        this.host = host;
        McpCaptureTools.register(this);
        McpLayerTools.register(this);
        McpEditTools.register(this);
        McpDrawTools.register(this);
    }

    void add(String name, String description, boolean readOnly, Map<String, Object> schema, Handler h) {
        tools.add(new Tool(name, description, readOnly, schema, h));
    }

    Tool find(String name) {
        for (Tool t : tools) if (t.name.equals(name)) return t;
        return null;
    }

    // ------------------------------------------------------------------ lookups

    CapturePanel capture(Args a) {
        String key = a.str("capture", null);
        CapturePanel cp = panel.findCapture(key);
        if (cp == null) {
            if (key == null || key.isEmpty()) throw new IllegalArgumentException("No capture is open. Create one with create_capture.");
            throw new IllegalArgumentException("No (unique) capture '" + key + "'. Use list_captures.");
        }
        return cp;
    }

    /** The addressed layer: 'layer' (0-based), else the selected one. */
    Block layer(CapturePanel cp, Args a) {
        List<Block> bl = cp.blocks();
        if (a.given("layer")) {
            int i = a.integer("layer");
            if (i < 0 || i >= bl.size()) throw new IllegalArgumentException("layer " + i + " does not exist (the capture has " + bl.size() + " layers, 0.." + (bl.size() - 1) + ")");
            return bl.get(i);
        }
        Block c = cp.agentCurrent();
        if (c == null || !bl.contains(c)) {
            if (bl.isEmpty()) throw new IllegalArgumentException("The capture has no layers.");
            throw new IllegalArgumentException("Say which layer ('layer': 0-based index); none is selected.");
        }
        return c;
    }

    Block layerOfKind(CapturePanel cp, Args a, String what, Block.Kind... kinds) {
        Block b = layer(cp, a);
        for (Block.Kind k : kinds) if (b.kind == k) return b;
        throw new IllegalArgumentException("layer " + cp.agentIndexOf(b) + " is a " + b.kind + " layer; " + what);
    }

    static void checkRoom(CapturePanel cp) {
        if (cp.blocks().size() >= MAX_LAYERS) throw new IllegalArgumentException("A capture holds at most " + MAX_LAYERS + " layers.");
    }

    static String text(Args a, String k) {
        String s = a.str(k);
        if (s.length() > MAX_TEXT) throw new IllegalArgumentException("'" + k + "' is too long (max " + MAX_TEXT + " characters)");
        return s;
    }

    /** Replaces control characters that cannot be drawn (as the "Send to BurpShot" path does). */
    static String clean(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t') || c == 0x7f || c == 0xFFFD) sb.append('.');
            else sb.append(c);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ description of a layer / capture

    static Map<String, Object> fontInfo(FontSpec f) {
        return f == null ? null : map("family", f.family, "size", f.size, "bold", f.bold, "italic", f.italic, "color", hex(f.color));
    }

    static Map<String, Object> borderInfo(Border b) {
        if (b == null || b.strokeNone()) return null;
        return map("color", hex(b.color), "width", b.width, "curvature", b.radius, "shadow", b.shadow);
    }

    static final String[] ALIGN = {"left", "center", "right"};

    Map<String, Object> layerInfo(CapturePanel cp, Block b, boolean full) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", cp.agentIndexOf(b));
        m.put("kind", b.kind.name());
        m.put("label", b.label);
        m.put("show_label", b.showLabel);
        if (b.overlay) m.put("drawing_layer", true);
        m.put("selected", b == cp.agentCurrent());
        m.put("annotations", b.annotations.size());
        if (b.kind == Block.Kind.IMAGE) {
            m.put("image_pixels", b.image == null ? null : b.image.getWidth() + "x" + b.image.getHeight());
        } else if (b.kind == Block.Kind.TABLE) {
            m.put("rows", b.rows.size());
            m.put("columns", b.rows.isEmpty() ? 0 : maxCols(b));
        } else {
            m.put("text_chars", b.text.length());
        }
        if (!full) return m;
        m.put("align", ALIGN[Math.max(0, Math.min(2, b.align))]);
        m.put("highlight_syntax", b.highlight);
        m.put("background", hex(b.background));
        m.put("beside_previous", b.beside);
        m.put("separator_after", b.separatorAfter);
        m.put("separator_color", hex(b.sepColor));
        m.put("separator_width", b.sepWidth);
        m.put("wrap", b.wrap);
        m.put("wrap_columns", b.wrapCols);
        m.put("max_lines", b.maxLines);
        m.put("image_max_width", b.imageMaxWidth);
        m.put("offset_x", b.offX);
        m.put("offset_y", b.offY);
        m.put("box_width", b.boxW);
        m.put("image_width", b.imageW);
        m.put("body_font", fontInfo(b.bodyFont));
        m.put("label_font", fontInfo(b.labelFont));
        m.put("border", borderInfo(b.border));
        if (b.isHttp()) {
            m.put("filters", map("include_first_line", b.incFirst, "include_headers", b.incHeaders, "include_body", b.incBody, "pretty", b.pretty,
                    "max_body_chars", b.maxBodyChars, "hidden_header_lines", new ArrayList<Object>(b.hiddenHeaders), "hidden_parameter_indexes", new ArrayList<Object>(b.hiddenParams)));
            m.put("body_window", map("mode", b.viewOn < 0 ? "auto" : b.viewOn == 0 ? "all" : "window", "unit", b.viewUnit == 0 ? "chars" : "lines",
                    "size", b.viewSize, "offset", b.viewOffset, "windowed_now", b.windowed(), "body_length", b.bodyLength()));
        }
        if (b.kind == Block.Kind.TERMINAL) {
            m.put("terminal", map("preset", b.preset, "theme", b.theme, "chrome", b.chrome, "title", b.title, "highlight_command", b.cmdStyle,
                    "color_by_indentation", b.indentColors));
        }
        return m;
    }

    static int maxCols(Block b) {
        int n = 0;
        for (List<String> r : b.rows) n = Math.max(n, r.size());
        return n;
    }

    Map<String, Object> captureInfo(CapturePanel cp, boolean layers) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", cp.captureId);
        m.put("title", panel.titleOf(cp));
        m.put("selected", cp == panel.selectedCapture());
        m.put("scale", cp.scale());
        m.put("max_width", cp.maxWidth());
        m.put("max_height", cp.maxHeight());
        m.put("ratio", Ratio.format(cp.ratio()));
        m.put("layout", cp.side() ? "SIDE_BY_SIDE" : "STACKED");
        Border f = cp.frame();
        m.put("transparent_background", f != null && f.noCanvas);
        m.put("background_color", f != null && f.canvas != null ? hex(f.canvas) : null);
        m.put("border", borderInfo(f));
        List<Block> bl = cp.blocks();
        m.put("layer_count", bl.size());
        if (layers) {
            List<Object> l = new ArrayList<>();
            for (Block b : bl) l.add(layerInfo(cp, b, false));
            m.put("layers", l);
        }
        return m;
    }

    // ------------------------------------------------------------------ files the agent may write / read

    /** The only folder agents save to / load from: the BurpShot screenshot folder, or ~/BurpShot. */
    static File outDir() throws IOException {
        File d = Persist.defaultShotDir();
        if (d == null) d = new File(System.getProperty("user.home"), "BurpShot");
        Files.createDirectories(d.toPath());
        return d;
    }

    /** A file inside {@link #outDir}: plain name only (letters, digits, dot, dash, underscore, space), fixed extension. */
    static File outFile(String name, String ext, boolean mustExist, boolean overwrite) throws IOException {
        String n = name == null ? "" : name.trim();
        if (n.toLowerCase().endsWith("." + ext)) n = n.substring(0, n.length() - ext.length() - 1);
        if (!n.matches("[A-Za-z0-9][A-Za-z0-9._ -]{0,99}") || n.contains("..")) {
            throw new IllegalArgumentException("file_name must be a plain name (letters, digits, '.', '-', '_', space; no folders)");
        }
        File f = new File(outDir(), n + "." + ext);
        if (mustExist && !f.isFile()) throw new IllegalArgumentException("No such file in " + outDir() + ": " + f.getName());
        if (!mustExist && f.exists() && !overwrite) throw new IllegalArgumentException(f.getName() + " already exists in " + outDir() + "; pass overwrite=true to replace it");
        return f;
    }

    static byte[] png(BufferedImage img) {
        try {
            return Png.encode(img);
        } catch (IOException e) {
            throw new IllegalStateException("could not encode the image: " + e.getMessage());
        }
    }

    /** The image scaled so its longer side is at most {@code maxDim} (0 = unchanged). */
    static BufferedImage fit(BufferedImage img, int maxDim) {
        int w = img.getWidth(), h = img.getHeight(), longest = Math.max(w, h);
        if (maxDim <= 0 || longest <= maxDim) return img;
        double k = maxDim / (double) longest;
        int nw = Math.max(1, (int) Math.round(w * k)), nh = Math.max(1, (int) Math.round(h * k));
        BufferedImage o = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = o.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(img, 0, 0, nw, nh, null);
        g.dispose();
        return o;
    }

    static BufferedImage decodePng(String b64) {
        try {
            if (b64.length() > 40_000_000) throw new IOException("image too large");
            String t = b64.trim();
            int comma = t.indexOf(',');
            if (t.startsWith("data:") && comma > 0) t = t.substring(comma + 1); // data: URLs are accepted
            byte[] raw = Base64.getMimeDecoder().decode(t.getBytes(StandardCharsets.US_ASCII));
            BufferedImage im = Png.decode(raw);
            BufferedImage o = new BufferedImage(im.getWidth(), im.getHeight(), BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = o.createGraphics();
            g.drawImage(im, 0, 0, null);
            g.dispose();
            return o;
        } catch (IllegalArgumentException | IOException e) {
            throw new IllegalArgumentException("png_base64 is not a valid PNG image (" + e.getMessage() + ")");
        }
    }

    static Border borderFrom(Args a, Border base) {
        if (a == null) return base;
        Border b = base == null ? new Border() : base.copy();
        if (a.has("enabled") && !a.bool("enabled", true)) {
            b.width = 0;
            b.shadow = 0;
            return b;
        }
        boolean wasNone = b.strokeNone();
        b.color = a.color("color", b.color);
        if (a.has("width")) b.width = a.integer("width", 0, Border.MAX_WIDTH, b.width);
        else if (wasNone && b.width <= 0) b.width = 2;
        b.radius = a.integer("curvature", 0, Border.MAX_RADIUS, b.radius);
        b.shadow = a.integer("shadow", 0, Border.MAX_SHADOW, b.shadow);
        b.clamp();
        return b;
    }

    static Map<String, Object> borderSchema() {
        return obj("A border. Omit or null = no border.",
                "enabled", bool("false switches the border off."),
                "color", color("Border colour."),
                "width", integer("Stroke width in px (0-" + Border.MAX_WIDTH + "); 2 when first enabled."),
                "curvature", integer("Corner radius in px (0-" + Border.MAX_RADIUS + ")."),
                "shadow", integer("Drop shadow strength in percent (0-" + Border.MAX_SHADOW + ")."));
    }

    static Map<String, Object> fontSchema(String what) {
        return obj(what + " Omit a key to keep it; null = the global font.",
                "family", str("Font family (unknown names fall back to SansSerif)."),
                "size", integer("Size in 1x pixels, 4-200."),
                "bold", bool(null), "italic", bool(null),
                "color", color("Text colour."));
    }

    static FontSpec fontFrom(Args a, FontSpec current, FontSpec global) {
        FontSpec f = (current != null ? current : global).copy();
        if (a.given("family")) {
            String fam = a.str("family").trim();
            if (fam.isEmpty() || fam.length() > 100) throw new IllegalArgumentException("family must be 1-100 characters");
            f.family = fam;
        }
        f.size = a.integer("size", 4, 200, f.size);
        f.bold = a.bool("bold", f.bold);
        f.italic = a.bool("italic", f.italic);
        f.color = a.color("color", f.color);
        return f;
    }

    /** A CharSequence that gives up when a (user supplied) regular expression runs too long - no catastrophic backtracking on the UI thread. */
    static final class TimedSeq implements CharSequence {
        private final CharSequence s;
        private final long deadline;
        private int n;

        TimedSeq(CharSequence s, long millis) {
            this.s = s;
            this.deadline = System.nanoTime() + millis * 1_000_000L;
        }

        public int length() {
            return s.length();
        }

        public char charAt(int i) {
            if ((++n & 0x3fff) == 0 && System.nanoTime() > deadline) throw new IllegalStateException("the regular expression took too long");
            return s.charAt(i);
        }

        public CharSequence subSequence(int a, int b) {
            return s.subSequence(a, b);
        }

        public String toString() {
            return s.toString();
        }
    }

    static java.util.regex.Pattern regex(String re, boolean caseSensitive) {
        if (re.length() > 300) throw new IllegalArgumentException("the regular expression is too long (max 300 characters)");
        try {
            return java.util.regex.Pattern.compile(re, caseSensitive ? 0 : java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        } catch (java.util.regex.PatternSyntaxException e) {
            throw new IllegalArgumentException("bad regular expression: " + e.getDescription());
        }
    }

    static Color colorOrNull(Args a, String k, Color current) {
        if (!a.has(k)) return current;
        return a.isNull(k) ? null : a.color(k, current);
    }
}
