package ptshot;

import ptshot.McpJson.Args;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static ptshot.McpJson.*;
import static ptshot.McpTools.CAPTURE;
import static ptshot.McpTools.LAYER;
import static ptshot.McpTools.POSITION;

/** MCP tools that add, remove, reorder and style layers. */
final class McpLayerTools {
    private McpLayerTools() {}

    private static int at(Args a) {
        return a.given("position") ? a.integer("position", 0, McpTools.MAX_LAYERS, 0) : Integer.MAX_VALUE;
    }

    static void register(McpTools t) {
        final Settings st = t.panel.settings();

        // ---------------------------------------------------------------- add layers
        t.add("add_http_layer", "Add a Request or Response layer (syntax coloured like Burp, with filters, Pretty / Raw and annotations). Give the raw message text, or a Burp Proxy history index.", false,
                schema(new String[]{"kind"}, "capture", CAPTURE, "kind", enumOf("Which kind of message.", "REQUEST", "RESPONSE"),
                        "raw", str("Raw HTTP message text (head, blank line, body)."),
                        "history_index", integer("Instead of raw: take the message from this Proxy history item (see list_burp_history)."),
                        "label", str("Label above the layer (default Request / Response)."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    Block.Kind kind = Block.Kind.valueOf(a.word("kind", "REQUEST", "RESPONSE"));
                    String raw;
                    if (a.given("history_index")) {
                        if (t.host == null) throw new IllegalArgumentException("Burp history is not available.");
                        McpTools.HistoryItem h = t.host.historyItem(a.integer("history_index", 0, Integer.MAX_VALUE / 2, 0));
                        raw = h == null ? null : kind == Block.Kind.REQUEST ? h.request : h.response;
                        if (raw == null) throw new IllegalArgumentException("That history item has no " + kind.name().toLowerCase() + ".");
                    } else {
                        raw = McpTools.text(a, "raw");
                    }
                    Block b = Block.http(kind, McpTools.clean(raw), st);
                    if (a.given("label")) b.label = label(a);
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_text_layer", "Add a plain text layer with a label (notes, a custom header, an explanation). Use annotations and style tools to refine it.", false,
                schema(new String[]{"text"}, "capture", CAPTURE, "text", str("The text."), "label", str("Label shown above the text (default 'Note')."),
                        "show_label", bool("Show the label (default true)."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    Block b = Block.custom(a.given("label") ? label(a) : "Note", st);
                    b.text = McpTools.clean(McpTools.text(a, "text"));
                    b.showLabel = a.bool("show_label", true);
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_websocket_layer", "Add a WebSocket layer: a transcript of WebSocket messages (a 'Client -> Server' / 'Server -> Client' heading and the payload; JSON is pretty-printed, binary shown as hex). Give the messages yourself, or indices from list_burp_websocket_history. It is a text layer, so filters, annotations and editing work as usual.", false,
                schema(NONE, "capture", CAPTURE,
                        "messages", arr(obj("One message.", "direction", enumOf("Which way it went.", "CLIENT_TO_SERVER", "SERVER_TO_CLIENT"),
                                "payload", str("The message text.")), "Messages in order (max " + WebSocketText.MAX_FRAMES + ")."),
                        "history_indices", arr(integer(null), "Instead of 'messages': indices from list_burp_websocket_history (max " + WebSocketText.MAX_FRAMES + ")."),
                        "pretty", bool("Pretty-print JSON payloads (default true)."), "label", str("Layer name (default 'WebSocket')."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    List<WebSocketText.Frame> frames = new ArrayList<>();
                    if (a.given("history_indices")) {
                        if (t.host == null) throw new IllegalArgumentException("Burp history is not available.");
                        List<Object> ix = a.list("history_indices");
                        if (ix.size() > WebSocketText.MAX_FRAMES) throw new IllegalArgumentException("Too many messages (max " + WebSocketText.MAX_FRAMES + ").");
                        for (Object o : ix) {
                            if (!(o instanceof Number)) throw new IllegalArgumentException("'history_indices' must be numbers.");
                            McpTools.WsItem w = t.host.webSocketItem(((Number) o).intValue());
                            if (w == null) throw new IllegalArgumentException("No such WebSocket history item: " + o);
                            WebSocketText.Frame f = new WebSocketText.Frame();
                            f.toServer = w.toServer;
                            f.payload = w.payload == null ? new byte[0] : w.payload;
                            f.time = w.time;
                            f.edited = w.edited;
                            frames.add(f);
                        }
                    } else {
                        List<Object> ms = a.list("messages");
                        if (ms == null || ms.isEmpty()) throw new IllegalArgumentException("Give 'messages' or 'history_indices'.");
                        if (ms.size() > WebSocketText.MAX_FRAMES) throw new IllegalArgumentException("Too many messages (max " + WebSocketText.MAX_FRAMES + ").");
                        for (Object o : ms) {
                            if (!(o instanceof Map)) throw new IllegalArgumentException("Each message must be an object with 'direction' and 'payload'.");
                            @SuppressWarnings("unchecked")
                            Args m = new Args((Map<String, Object>) o);
                            String dir = m.word("direction", "CLIENT_TO_SERVER", "SERVER_TO_CLIENT");
                            if (dir == null) throw new IllegalArgumentException("Each message needs a 'direction'.");
                            WebSocketText.Frame f = new WebSocketText.Frame();
                            f.toServer = dir.startsWith("CLIENT");
                            f.payload = McpTools.clean(McpTools.text(m, "payload")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                            frames.add(f);
                        }
                    }
                    Block b = ((MainPanel) t.panel).webSocketBlock(WebSocketText.format(frames, a.bool("pretty", true)));
                    if (a.given("label")) {
                        b.label = label(a);
                    }
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_terminal_layer", "Add a terminal window layer: pasted command output in a Windows cmd / PowerShell / Ubuntu / Kali / macOS look. ANSI colour codes (ESC[...m) in the text are kept and drawn. See list_terminal_presets.", false,
                schema(new String[]{"text"}, "capture", CAPTURE, "text", str("Terminal output; may contain ANSI escape sequences."),
                        "preset", str("Colour scheme name (default 'Kali')."), "theme", enumOf("Dark or light variant (default: the scheme's)", "DARK", "LIGHT"),
                        "window_frame", enumOf("Window title bar style (default: the scheme's).", "NONE", "WINDOWS", "MAC", "LINUX"),
                        "title", str("Window title text."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    String preset = a.str("preset", "Kali");
                    if (!Term.presets().containsKey(preset)) throw new IllegalArgumentException("unknown preset '" + preset + "'. See list_terminal_presets.");
                    Block b = Block.terminal(preset, st);
                    String theme = a.word("theme", "DARK", "LIGHT");
                    if (theme != null && !theme.equals(b.theme)) applyScheme(b, b.preset, theme);
                    if (a.given("window_frame")) b.chrome = a.word("window_frame", "NONE", "WINDOWS", "MAC", "LINUX");
                    if (a.given("title")) b.title = cut(a.str("title"), 200);
                    McpEditTools.setText(b, McpTools.text(a, "text")); // keeps the ANSI colour codes
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_table_layer", "Add a table layer (like Burp's Intruder results, Proxy history...). Start from a template (list_table_templates) or give the rows yourself; row 0 is the header.", false,
                schema(NONE, "capture", CAPTURE, "template", str("Template name from list_table_templates."),
                        "rows", arr(arr(str(null), null), "Rows of cells (row 0 = header). Max 500 rows x 50 columns."), "label", str("Layer name."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    List<List<String>> rows;
                    String name;
                    if (a.given("template")) {
                        name = a.str("template");
                        rows = Templates.all().get(name);
                        if (rows == null) throw new IllegalArgumentException("Unknown template '" + name + "'. See list_table_templates.");
                    } else {
                        rows = rowsOf(a.list("rows"));
                        name = "Table";
                    }
                    Block b = Block.table(a.given("label") ? label(a) : name, rows, st);
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_image_layer", "Add an image layer from a PNG (base64). Use it for screenshots, diagrams or anything you rendered yourself.", false,
                schema(new String[]{"png_base64"}, "capture", CAPTURE, "png_base64", str("The PNG file, base64 encoded (a data: URL is fine)."),
                        "label", str("Layer name."), "width", integer("Displayed width in 1x pixels (40-5000). Default 500."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    BufferedImage im = McpTools.decodePng(a.str("png_base64"));
                    Block b = Block.image(im);
                    if (a.given("label")) b.label = label(a);
                    b.imageMaxWidth = a.integer("width", 40, 5000, 500);
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("add_rendered_html", "Render HTML (a snippet or a whole page; no scripts, no network) to an image layer, e.g. to show how a response page looks.", false,
                schema(new String[]{"html"}, "capture", CAPTURE, "html", str("The HTML source."), "width", integer("Render width in 1x pixels (100-3000, default 700)."),
                        "label", str("Layer name."), "position", POSITION), a -> {
                    CapturePanel cp = t.capture(a);
                    McpTools.checkRoom(cp);
                    int w = a.integer("width", 100, 3000, 700);
                    BufferedImage im = Html.render(McpTools.text(a, "html"), w, 2.0);
                    Block b = Block.image(im);
                    b.imageMaxWidth = Math.max(40, Math.min(900, w));
                    if (a.given("label")) b.label = label(a);
                    cp.agent(b, () -> {
                        cp.agentInsert(b, at(a));
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        // ---------------------------------------------------------------- manage layers
        t.add("get_layer", "Everything about one layer: kind, label, the text (HTTP / text / terminal) or rows (table), every style setting, filters, body window, annotations.", true,
                schema(NONE, "capture", CAPTURE, "layer", LAYER, "text_max_chars", integer("Cut the returned text after this many characters (default 20000, max 500000).")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    Map<String, Object> m = t.layerInfo(cp, b, true);
                    int max = a.integer("text_max_chars", 100, 500_000, 20_000);
                    if (b.kind == Block.Kind.TABLE) {
                        List<Object> rows = new ArrayList<>();
                        for (int i = 0; i < Math.min(b.rows.size(), 200); i++) rows.add(new ArrayList<Object>(b.rows.get(i)));
                        m.put("rows_data", rows);
                    } else if (b.kind != Block.Kind.IMAGE) {
                        String txt = b.text;
                        m.put("text", txt.length() > max ? txt.substring(0, max) : txt);
                        m.put("text_truncated", txt.length() > max);
                        if (b.kind == Block.Kind.TERMINAL) m.put("raw_with_ansi_codes", b.raw.length() > max ? b.raw.substring(0, max) : b.raw);
                    }
                    return m;
                });

        t.add("delete_layer", "Delete a layer (undoable with the undo tool).", false, schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
            CapturePanel cp = t.capture(a);
            Block b = t.layer(cp, a);
            cp.agent(null, () -> {
                cp.agentRemove(b);
                return null;
            });
            return t.captureInfo(cp, true);
        });

        t.add("duplicate_layer", "Duplicate a layer (placed right after the original).", false, schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
            CapturePanel cp = t.capture(a);
            McpTools.checkRoom(cp);
            Block b = t.layer(cp, a);
            Block d = b.duplicate();
            cp.agent(d, () -> {
                cp.agentInsert(d, cp.agentIndexOf(b) + 1);
                return null;
            });
            return t.layerInfo(cp, d, false);
        });

        t.add("move_layer", "Change the order of the layers: move a layer to another position in the list.", false,
                schema(new String[]{"to_index"}, "capture", CAPTURE, "layer", LAYER, "to_index", integer("New 0-based position.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    cp.agent(b, () -> {
                        cp.agentMove(b, a.integer("to_index", 0, McpTools.MAX_LAYERS, 0));
                        return null;
                    });
                    return t.captureInfo(cp, true);
                });

        t.add("select_layer", "Select a layer in BurpShot (what the user then sees in the editor).", false, schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
            CapturePanel cp = t.capture(a);
            Block b = t.layer(cp, a);
            t.panel.selectCapture(cp);
            cp.agent(b, () -> null);
            return t.layerInfo(cp, b, false);
        });

        t.add("convert_layer_to_image", "Turn a text / table / terminal layer into an image layer (what Crop does; the text can no longer be edited). Needed before crop_layer / erase_region / cut_out_layer_band on a text layer.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER, "replace", bool("Replace the layer (default) instead of adding the image after it.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    if (b.kind == Block.Kind.IMAGE) throw new IllegalArgumentException("The layer is already an image.");
                    if (!a.bool("replace", true)) McpTools.checkRoom(cp);
                    final Block[] nb = new Block[1];
                    cp.agent(null, () -> {
                        nb[0] = cp.agentRasterize(b, a.bool("replace", true));
                        return null;
                    });
                    return t.layerInfo(cp, nb[0], false);
                });

        // ---------------------------------------------------------------- style and position
        t.add("set_layer_style", "Style, layout and position of one layer (the Style & layout tab): label, alignment, fonts, background, side-by-side placement, separators, wrapping, border, and manual position / size. Only what you give is changed.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER,
                        "label", str("Label text."), "show_label", bool(null),
                        "align", enumOf("Horizontal position on the canvas (resets a manual horizontal move).", "left", "center", "right"),
                        "highlight_syntax", bool("Syntax colouring of the text (JSON, headers, parameters, markup)."),
                        "background", color("Fill behind the layer's text; null = none."),
                        "beside_previous", bool("Place this layer side by side with the previous one."),
                        "separator_after", bool("Draw a separator line after this layer / row."), "separator_color", color("null = global."),
                        "separator_width", integer("0 = global, 1-20 px."),
                        "wrap", bool("Wrap long lines."), "wrap_columns", integer("0-500 characters."), "max_lines", integer("Cut after this many lines (0 = no limit, max 600)."),
                        "image_max_width", integer("Image layers: maximum displayed width, 40-5000."),
                        "body_font", McpTools.fontSchema("Text font of the layer."), "label_font", McpTools.fontSchema("Label font."),
                        "border", McpTools.borderSchema(),
                        "offset_x", num("Manual horizontal move in 1x px (what dragging in the preview does)."), "offset_y", num("Manual vertical move in 1x px."),
                        "box_width", num("Text layers: fixed box width in 1x px (0 = automatic)."), "image_width", num("Image layers: fixed displayed width in 1x px (0 = automatic)."),
                        "reset_position", bool("Drop all manual moves and sizes.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    cp.agent(b, () -> {
                        applyStyle(cp, b, a, st);
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });
    }

    private static String label(Args a) {
        return cut(a.str("label"), 500);
    }

    static String cut(String s, int n) {
        return s.length() > n ? s.substring(0, n) : s;
    }

    static List<List<String>> rowsOf(List<Object> rows) {
        if (rows == null || rows.isEmpty()) throw new IllegalArgumentException("'rows' must be a non-empty list of rows");
        if (rows.size() > 500) throw new IllegalArgumentException("a table has at most 500 rows");
        List<List<String>> out = new ArrayList<>();
        for (Object r : rows) {
            if (!(r instanceof List)) throw new IllegalArgumentException("every row must be a list of cells");
            List<String> row = new ArrayList<>();
            if (((List<?>) r).size() > 50) throw new IllegalArgumentException("a table has at most 50 columns");
            for (Object c : (List<?>) r) {
                String s = c == null ? "" : c instanceof String ? (String) c : c instanceof Number && ((Number) c).doubleValue() == Math.rint(((Number) c).doubleValue()) ? String.valueOf(((Number) c).longValue()) : String.valueOf(c);
                row.add(cut(McpTools.clean(s), 2000));
            }
            out.add(row);
        }
        return out;
    }

    /** What picking a scheme / theme in the Terminal bar does: takes over the scheme's colours, frame and title, drops colour overrides. */
    static void applyScheme(Block b, String presetName, String theme) {
        Term.Preset p = Term.preset(presetName);
        b.preset = p.name;
        b.theme = theme;
        b.background = null;
        Term.Look lk = Term.look(b);
        b.background = lk.bg;
        if (b.bodyFont != null) b.bodyFont.color = lk.fg;
        b.palette = null;
        b.accents = null;
        b.chrome = p.chrome;
        b.title = p.title;
    }

    static void applyStyle(CapturePanel cp, Block b, Args a, Settings st) {
        if (a.given("label")) b.label = label(a);
        b.showLabel = a.bool("show_label", b.showLabel);
        String al = a.word("align", "left", "center", "right");
        if (al != null) {
            b.align = al.equals("left") ? 0 : al.equals("center") ? 1 : 2;
            b.offX = 0;
        }
        b.highlight = a.bool("highlight_syntax", b.highlight);
        b.background = McpTools.colorOrNull(a, "background", b.background);
        if (a.has("beside_previous")) b.beside = a.bool("beside_previous", false) && cp.agentIndexOf(b) > 0;
        b.separatorAfter = a.bool("separator_after", b.separatorAfter);
        b.sepColor = McpTools.colorOrNull(a, "separator_color", b.sepColor);
        b.sepWidth = a.integer("separator_width", 0, 20, b.sepWidth);
        b.wrap = a.bool("wrap", b.wrap);
        b.wrapCols = a.integer("wrap_columns", 0, 500, b.wrapCols);
        b.maxLines = a.integer("max_lines", 0, 600, b.maxLines);
        b.imageMaxWidth = a.integer("image_max_width", 40, 5000, b.imageMaxWidth);
        if (a.has("body_font")) b.bodyFont = a.isNull("body_font") ? null : McpTools.fontFrom(a.obj("body_font"), b.bodyFont, st.bodyFont);
        if (a.has("label_font")) b.labelFont = a.isNull("label_font") ? null : McpTools.fontFrom(a.obj("label_font"), b.labelFont, st.labelFont);
        if (a.has("border")) {
            if (a.isNull("border")) b.border = null;
            else {
                Border nb = McpTools.borderFrom(a.obj("border"), b.border);
                b.border = nb.strokeNone() ? null : nb;
            }
        }
        if (a.bool("reset_position", false)) b.offX = b.offY = b.boxW = b.imageW = 0;
        b.offX = a.dbl("offset_x", -100000, 100000, b.offX);
        b.offY = a.dbl("offset_y", -100000, 100000, b.offY);
        b.boxW = a.dbl("box_width", 0, 100000, b.boxW);
        b.imageW = a.dbl("image_width", 0, 100000, b.imageW);
    }
}
