package ptshot;

import ptshot.McpJson.Args;
import ptshot.McpJson.Result;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ptshot.McpJson.*;
import static ptshot.McpTools.CAPTURE;

/** MCP tools about whole captures: tabs, output options, undo, render / save / export, global settings, Burp history. */
final class McpCaptureTools {
    private McpCaptureTools() {}

    static void register(McpTools t) {
        final MainPanel panel = t.panel;

        t.add("list_captures", "List the open capture tabs of BurpShot (id, title, number of layers, scale, which one is selected).", true, schema(NONE), a -> {
            List<Object> l = new ArrayList<>();
            for (CapturePanel cp : panel.captures()) l.add(t.captureInfo(cp, false));
            return map("captures", l);
        });

        t.add("get_capture", "Everything about one capture: title, output scale, max width, background and border options, and its layers in order (index, kind, label...). Use layer indexes from here in the other tools.", true,
                schema(NONE, "capture", CAPTURE), a -> t.captureInfo(t.capture(a), true));

        t.add("create_capture", "Open a new capture tab. Give a raw HTTP request (and optionally response) to start it with those layers - exactly like 'Send to BurpShot' - or give neither for an empty capture to which you add layers.", false,
                schema(NONE, "title", str("Tab title."), "request", str("Raw HTTP request text."), "response", str("Raw HTTP response text.")), a -> {
                    List<Block> blocks = new ArrayList<>();
                    Settings st = panel.settings();
                    if (a.given("request")) {
                        Block rq = Block.http(Block.Kind.REQUEST, McpTools.clean(McpTools.text(a, "request")), st);
                        blocks.add(rq);
                        if (a.given("response")) {
                            rq.separatorAfter = true;
                            blocks.add(Block.http(Block.Kind.RESPONSE, McpTools.clean(McpTools.text(a, "response")), st));
                        }
                    } else if (a.given("response")) {
                        blocks.add(Block.http(Block.Kind.RESPONSE, McpTools.clean(McpTools.text(a, "response")), st));
                    }
                    CapturePanel cp = panel.createCapture(a.str("title", null), blocks);
                    return t.captureInfo(cp, true);
                });

        t.add("close_capture", "Close a capture tab. Its saved copy is deleted too (like the tab's x button). This cannot be undone.", false, schema(NONE, "capture", CAPTURE), a -> {
            CapturePanel cp = t.capture(a);
            String title = panel.titleOf(cp);
            panel.closeCapture(cp);
            return "Closed '" + title + "'.";
        });

        t.add("rename_capture", "Rename a capture tab.", false, schema(new String[]{"title"}, "capture", CAPTURE, "title", str("New tab title (max 60 characters).")), a -> {
            CapturePanel cp = t.capture(a);
            String title = a.str("title");
            if (title.trim().isEmpty()) throw new IllegalArgumentException("title is empty");
            panel.renameCapture(cp, title);
            return t.captureInfo(cp, false);
        });

        t.add("select_capture", "Bring a capture tab to the front in BurpShot.", false, schema(NONE, "capture", CAPTURE), a -> {
            CapturePanel cp = t.capture(a);
            panel.selectCapture(cp);
            return t.captureInfo(cp, false);
        });

        t.add("set_capture_options", "Output options of one capture: scale (output pixel density), maximum width, the background behind the layers (transparent, an own colour, or the global colour) and the border / curvature / shadow around the whole image. Only the options you give are changed.", false,
                schema(NONE, "capture", CAPTURE,
                        "scale", num("Output scale 1-4 (2 = retina)."),
                        "max_width", integer("Maximum width in 1x pixels (0 = unlimited, max 5000). Text wraps and images shrink to fit. Not applied while a ratio is set (the ratio decides the shape)."),
                        "max_height", integer("Maximum height in 1x pixels (0 = unlimited, max 20000). Long text is trimmed to ... keeping annotated lines, then images shrink. Not applied while a ratio is set."),
                        "ratio", str("Aspect ratio width:height of the finished image, e.g. 4:3, 16:9 or 1.5; off / 0 = free. Default 2:1. The text re-wraps wider or narrower until the image has that shape; if the content is still too tall, long text is trimmed to ... (annotated lines are kept). Nothing is scaled or padded. While a ratio is set max_width and max_height do not apply."),
                        "layout", enumOf("STACKED (one above the other) or SIDE_BY_SIDE (every layer in one row, request | response). A capture is one or the other, never both.", "STACKED", "SIDE_BY_SIDE"),
                        "transparent_background", bool("true = no background and no margin around the layers; the PNG is transparent where there is no layer."),
                        "background_color", color("Background colour of this capture; null = use the global background colour."),
                        "border", McpTools.borderSchema()), a -> {
                    CapturePanel cp = t.capture(a);
                    cp.agent(null, () -> {
                        if (a.given("scale")) cp.agentSetScale(a.dbl("scale", 1, 4, 2));
                        if (a.given("max_width")) cp.agentSetMaxWidth(a.integer("max_width", 0, 5000, 900));
                        if (a.given("max_height")) cp.agentSetMaxHeight(a.integer("max_height", 0, 20000, 0));
                        if (a.given("ratio")) cp.agentSetRatio(Ratio.parse(a.str("ratio", "off")));
                        if (a.given("layout")) cp.agentSetSide("SIDE_BY_SIDE".equals(a.word("layout", "STACKED", "SIDE_BY_SIDE")));
                        if (a.has("transparent_background") || a.has("background_color") || a.has("border")) {
                            Border f = cp.frame();
                            Border nb = f == null ? new Border() : f.copy();
                            if (f == null) nb.width = 0;
                            if (a.has("border")) {
                                boolean noCanvas = nb.noCanvas;
                                Color canvas = nb.canvas;
                                if (a.isNull("border")) {
                                    nb.width = 0;
                                    nb.shadow = 0;
                                    nb.radius = 0;
                                } else {
                                    nb = McpTools.borderFrom(a.obj("border"), nb);
                                }
                                nb.noCanvas = noCanvas;
                                nb.canvas = canvas;
                            }
                            if (a.has("transparent_background")) nb.noCanvas = a.bool("transparent_background", false);
                            if (a.has("background_color")) nb.canvas = a.isNull("background_color") ? null : a.color("background_color", null);
                            cp.agentSetFrame(nb);
                        }
                        return null;
                    });
                    return t.captureInfo(cp, false);
                });

        t.add("undo", "Undo the last change in a capture (agent edits are one step each, like the user's own edits).", false, schema(NONE, "capture", CAPTURE), a -> {
            CapturePanel cp = t.capture(a);
            return cp.agentUndo() ? t.captureInfo(cp, true) : map("message", "Nothing to undo.");
        });

        t.add("redo", "Redo what was undone.", false, schema(NONE, "capture", CAPTURE), a -> {
            CapturePanel cp = t.capture(a);
            return cp.agentRedo() ? t.captureInfo(cp, true) : map("message", "Nothing to redo.");
        });

        t.add("render_capture", "Render the capture as it would be saved and return it as an image so you can check the result. Use save_capture_png for the full-resolution file.", true,
                schema(NONE, "capture", CAPTURE, "max_dimension", integer("Longest side of the returned preview in pixels (default 1600, 0 = full size).")), a -> {
                    CapturePanel cp = t.capture(a);
                    BufferedImage img = cp.renderNow();
                    BufferedImage shown = McpTools.fit(img, a.integer("max_dimension", 0, 8000, 1600));
                    return new Result(map("width", img.getWidth(), "height", img.getHeight(), "returned_width", shown.getWidth(), "returned_height", shown.getHeight(),
                            "scale", cp.scale(), "transparent", img.getColorModel().hasAlpha())).image(McpTools.png(shown));
                });

        t.add("save_capture_png", "Save the rendered capture as a PNG file in BurpShot's screenshot folder (agents cannot write anywhere else). The file is not encrypted.", false,
                schema(new String[]{"file_name"}, "capture", CAPTURE, "file_name", str("Plain file name without folders, e.g. 'login-bypass'. '.png' is added."),
                        "overwrite", bool("Replace an existing file of that name (default false).")), a -> {
                    CapturePanel cp = t.capture(a);
                    File f = McpTools.outFile(a.str("file_name"), "png", false, a.bool("overwrite", false));
                    BufferedImage img = cp.renderNow();
                    Files.write(f.toPath(), McpTools.png(img));
                    return map("saved", f.getAbsolutePath(), "width", img.getWidth(), "height", img.getHeight());
                });

        t.add("copy_capture_image", "Copy the rendered capture to the system clipboard (the 'Copy image' button).", false, schema(NONE, "capture", CAPTURE), a -> {
            CapturePanel cp = t.capture(a);
            cp.agentCopyImage();
            return cp.agentStatus();
        });

        t.add("export_capture_archive", "Save the whole capture (layers, annotations, images) as an editable .burpshot archive in BurpShot's screenshot folder. Not encrypted.", false,
                schema(new String[]{"file_name"}, "capture", CAPTURE, "file_name", str("Plain file name; '.burpshot' is added."), "overwrite", bool("Replace an existing file.")), a -> {
                    CapturePanel cp = t.capture(a);
                    File f = McpTools.outFile(a.str("file_name"), "burpshot", false, a.bool("overwrite", false));
                    byte[] zip = CaptureArchive.pack(cp.captureId == null ? java.util.UUID.randomUUID().toString() : cp.captureId, panel.titleOf(cp), cp.scale(), cp.maxWidth(), cp.maxHeight(), cp.ratio(), cp.side(), cp.frame(), cp.blocks(), McpTools.png(cp.renderNow()));
                    Files.write(f.toPath(), zip);
                    return map("saved", f.getAbsolutePath(), "bytes", zip.length);
                });

        t.add("import_capture_archive", "Open a .burpshot archive from BurpShot's screenshot folder as a new capture tab.", false,
                schema(new String[]{"file_name"}, "file_name", str("Plain file name of an existing .burpshot file in the screenshot folder.")), a -> {
                    File f = McpTools.outFile(a.str("file_name"), "burpshot", true, true);
                    if (f.length() > 256L << 20) throw new IllegalArgumentException("the archive is too large");
                    Store.Restored r = CaptureArchive.unpack(Files.readAllBytes(f.toPath()));
                    if (r.blocks.isEmpty()) throw new IllegalArgumentException("the archive contains no layers");
                    panel.openImported(r);
                    return t.captureInfo(panel.selectedCapture(), true);
                });

        // ---------------------------------------------------------------- global settings
        t.add("get_global_settings", "The global defaults every capture starts from: fonts, colours, spacing, wrapping, output scale / width and the syntax colours.", true, schema(NONE), a -> settingsInfo(panel.settings()));

        Map<String, Object> synProps = new LinkedHashMap<>();
        for (String n : Settings.SYN_NAMES) synProps.put(n, color(null));
        Map<String, Object> synSchema = obj("Syntax colours by name.");
        ((Map<String, Object>) synSchema.get("properties")).putAll(synProps);
        t.add("set_global_settings", "Change global defaults (the Global settings dialog). Only the values you give change; they are clamped to the dialog's ranges and saved with the Burp project preferences. All open captures are redrawn.", false,
                schema(NONE,
                        "body_font", McpTools.fontSchema("Default text font."), "label_font", McpTools.fontSchema("Default font of the Request / Response labels."),
                        "background_color", color("Default background."), "separator_color", color(null), "separator_width", integer("1-20."),
                        "margin", integer("0-100."), "row_gap", integer("0-100."), "column_gap", integer("0-200."), "label_gap", integer("0-50."),
                        "wrap_columns", integer("0-500."), "max_lines", integer("0-600."), "label_ratio", num("Label size = body size x ratio (0 = fixed label size)."),
                        "max_width", integer("0-5000."), "max_height", integer("0-20000."), "ratio", str("Width:height such as 4:3, or off."),
                        "layout", enumOf("Layout of NEW captures.", "STACKED", "SIDE_BY_SIDE"), "json_width", integer("0-400. JSON in the Pretty view: containers that fit this many characters stay on one line (0 = one value per line)."), "wrap", bool(null), "scale", num("1-4."), "syntax_colors", synSchema), a -> {
                    Settings st = panel.settings();
                    Settings n = new Settings();
                    n.copyFrom(st);
                    if (a.given("body_font")) n.bodyFont = McpTools.fontFrom(a.obj("body_font"), st.bodyFont, st.bodyFont);
                    if (a.given("label_font")) n.labelFont = McpTools.fontFrom(a.obj("label_font"), st.labelFont, st.labelFont);
                    n.background = a.color("background_color", n.background);
                    n.sepColor = a.color("separator_color", n.sepColor);
                    n.sepWidth = a.integer("separator_width", 1, 20, n.sepWidth);
                    n.margin = a.integer("margin", 0, 100, n.margin);
                    n.rowGap = a.integer("row_gap", 0, 100, n.rowGap);
                    n.colGap = a.integer("column_gap", 0, 200, n.colGap);
                    n.labelGap = a.integer("label_gap", 0, 50, n.labelGap);
                    n.wrapCols = a.integer("wrap_columns", 0, 500, n.wrapCols);
                    n.maxLines = a.integer("max_lines", 0, 600, n.maxLines);
                    n.labelRatio = a.dbl("label_ratio", 0, 4, n.labelRatio);
                    n.maxWidth = a.integer("max_width", 0, 5000, n.maxWidth);
                    n.maxHeight = a.integer("max_height", 0, 20000, n.maxHeight);
                    if (a.given("ratio")) n.ratio = Ratio.parse(a.str("ratio", "off"));
                    if (a.given("layout")) n.sideBySide = "SIDE_BY_SIDE".equals(a.word("layout", "STACKED", "SIDE_BY_SIDE"));
                    n.jsonWidth = a.integer("json_width", 0, 400, n.jsonWidth);
                    n.wrap = a.bool("wrap", n.wrap);
                    n.scale = a.dbl("scale", 1, 4, n.scale);
                    Args sc = a.obj("syntax_colors");
                    if (sc != null) for (int i = 0; i < Settings.SYN_NAMES.length; i++) n.syn[i] = sc.color(Settings.SYN_NAMES[i], n.syn[i]);
                    n.sanitize();
                    st.copyFrom(n);
                    panel.settingsChanged();
                    return settingsInfo(st);
                });

        t.add("export_global_settings", "Save the global settings to a JSON file in BurpShot's screenshot folder (what the Export button does).", false,
                schema(new String[]{"file_name"}, "file_name", str("Plain file name; '.json' is added."), "overwrite", bool(null)), a -> {
                    File f = McpTools.outFile(a.str("file_name"), "json", false, a.bool("overwrite", false));
                    SettingsFile.export(f, panel.settings());
                    return map("saved", f.getAbsolutePath());
                });

        t.add("import_global_settings", "Load global settings from a JSON file in BurpShot's screenshot folder (validated and clamped).", false,
                schema(new String[]{"file_name"}, "file_name", str("Plain file name of an exported settings file.")), a -> {
                    File f = McpTools.outFile(a.str("file_name"), "json", true, true);
                    Settings n = SettingsFile.read(f);
                    panel.settings().copyFrom(n);
                    panel.settingsChanged();
                    return settingsInfo(panel.settings());
                });

        // ---------------------------------------------------------------- reference lists
        t.add("list_terminal_presets", "The terminal colour schemes (Windows cmd, PowerShell, Ubuntu, Kali, macOS...) with their window frame and default theme.", true, schema(NONE), a -> {
            List<Object> l = new ArrayList<>();
            for (Term.Preset p : Term.presets().values()) l.add(map("name", p.name, "window_frame", p.chrome, "default_theme", p.defaultTheme, "default_title", p.title));
            return map("presets", l, "themes", java.util.Arrays.asList("DARK", "LIGHT"), "window_frames", java.util.Arrays.asList("NONE", "WINDOWS", "MAC", "LINUX"));
        });

        t.add("list_table_templates", "The table templates (Burp Intruder results, Proxy history...) that add_table_layer can start from.", true, schema(NONE), a -> {
            List<Object> l = new ArrayList<>();
            for (Map.Entry<String, List<List<String>>> e : Templates.all().entrySet()) l.add(map("name", e.getKey(), "rows", e.getValue().size(), "header", e.getValue().get(0)));
            return map("templates", l);
        });

        // ---------------------------------------------------------------- Burp
        if (t.host != null) {
            t.add("list_burp_history", "List Burp's Proxy history (newest last): index, method, URL, status. Use the index with add_capture_from_burp_history or add_http_layer. Returns at most 100 items per call. Only items of domains the user allowed are shown; the user is asked the first time a domain comes up.", true,
                    schema(NONE, "from", integer("First history index to list (0 = oldest). Default: the last 'count' items."), "count", integer("How many (1-100, default 25)."),
                            "url_regex", str("Only items whose URL matches this regular expression (max 300 characters).")), a -> {
                        int n = t.host.historySize(), count = a.integer("count", 1, 100, 25);
                        int from = a.given("from") ? a.integer("from", 0, Math.max(0, n), 0) : Math.max(0, n - count);
                        List<Object> l = new ArrayList<>();
                        for (McpTools.HistoryItem h : t.host.history(from, count, a.str("url_regex", null))) l.add(map("index", h.index, "method", h.method, "url", h.url, "status", h.status, "mime", h.mime));
                        int hidden = t.host.hiddenInLastListing();
                        if (hidden > 0) {
                            return map("history_size", n, "items", l, "hidden_items", hidden,
                                    "note", hidden + " item(s) are left out: their domain is not allowed (or the user has not answered yet). The user decides this per domain; do not try to get around it.");
                        }
                        return map("history_size", n, "items", l);
                    });

            t.add("list_burp_websocket_history", "List Burp's Proxy WebSocket history (newest last): index, URL, direction, time, size and a short preview. Use the indices with add_websocket_layer. Returns at most 100 items per call. Only items of domains the user allowed are shown; the user is asked the first time a domain comes up.", true,
                    schema(NONE, "from", integer("First index to list (0 = oldest). Default: the last 'count' items."), "count", integer("How many (1-100, default 25)."),
                            "url_regex", str("Only items whose WebSocket URL matches this regular expression (max 300 characters).")), a -> {
                        int n = t.host.webSocketSize(), count = a.integer("count", 1, 100, 25);
                        int from = a.given("from") ? a.integer("from", 0, Math.max(0, n), 0) : Math.max(0, n - count);
                        List<Object> l = new ArrayList<>();
                        for (McpTools.WsItem w : t.host.webSocketHistory(from, count, a.str("url_regex", null))) {
                            l.add(map("index", w.index, "url", WebSocketText.wsUrl(w.url), "direction", w.toServer ? "CLIENT_TO_SERVER" : "SERVER_TO_CLIENT", "time", w.time,
                                    "bytes", w.length, "preview", w.preview));
                        }
                        int hidden = t.host.hiddenInLastListing();
                        if (hidden > 0) {
                            return map("history_size", n, "items", l, "hidden_items", hidden,
                                    "note", hidden + " item(s) are left out: their domain is not allowed (or the user has not answered yet). The user decides this per domain; do not try to get around it.");
                        }
                        return map("history_size", n, "items", l);
                    });

            t.add("add_capture_from_burp_history", "Open a new capture from a Proxy history item: its request and response as layers (the same as right-click > Send to BurpShot).", false,
                    schema(new String[]{"index"}, "index", integer("History index (see list_burp_history)."), "include_response", bool("Default true."), "title", str("Tab title.")), a -> {
                        McpTools.HistoryItem h = t.host.historyItem(a.integer("index", 0, Integer.MAX_VALUE / 2, 0));
                        if (h == null || h.request == null) throw new IllegalArgumentException("No such history item.");
                        String resp = a.bool("include_response", true) ? h.response : null;
                        panel.addCapture(a.str("title", h.method + " " + h.url), h.request, resp);
                        return t.captureInfo(panel.selectedCapture(), true);
                    });
        }
    }

    static Map<String, Object> settingsInfo(Settings s) {
        Map<String, Object> syn = new LinkedHashMap<>();
        for (int i = 0; i < Settings.SYN_NAMES.length; i++) syn.put(Settings.SYN_NAMES[i], hex(s.syn[i]));
        return map("body_font", McpTools.fontInfo(s.bodyFont), "label_font", McpTools.fontInfo(s.labelFont), "background_color", hex(s.background),
                "separator_color", hex(s.sepColor), "separator_width", s.sepWidth, "margin", s.margin, "row_gap", s.rowGap, "column_gap", s.colGap,
                "label_gap", s.labelGap, "wrap_columns", s.wrapCols, "max_lines", s.maxLines, "label_ratio", s.labelRatio, "max_width", s.maxWidth, "max_height", s.maxHeight, "ratio", Ratio.format(s.ratio), "layout", s.sideBySide ? "SIDE_BY_SIDE" : "STACKED", "json_width", s.jsonWidth,
                "wrap", s.wrap, "scale", s.scale, "syntax_colors", syn);
    }
}
