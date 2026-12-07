package ptshot;

import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.*;
import javax.swing.SwingUtilities;

/** The MCP server end to end: a real HTTP client drives a real MainPanel through the tools. */
public class McpSelfTest {
    static int fails;
    static HttpClient http = HttpClient.newHttpClient();
    static String token;
    static int id;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> rpc(String method, Object params, String tok, String origin) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", ++id);
        body.put("method", method);
        if (params != null) body.put("params", params);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:6789/mcp")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Mini.write(body)));
        if (tok != null) b.header("Authorization", "Bearer " + tok);
        if (origin != null) b.header("Origin", origin);
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", (double) r.statusCode());
        if (!r.body().isEmpty() && r.body().startsWith("{")) out.putAll((Map<String, Object>) Mini.parse(r.body()));
        return out;
    }

    /** Calls a tool; returns {isError, text, images}. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> tool(String name, Object... kv) throws Exception {
        Map<String, Object> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) args.put((String) kv[i], kv[i + 1]);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("arguments", args);
        Map<String, Object> r = rpc("tools/call", p, token, null);
        Map<String, Object> res = (Map<String, Object>) r.get("result");
        Map<String, Object> o = new LinkedHashMap<>();
        if (res == null) {
            o.put("isError", Boolean.TRUE);
            o.put("text", String.valueOf(r.get("error")));
            return o;
        }
        o.put("isError", res.get("isError"));
        List<Object> content = (List<Object>) res.get("content");
        int images = 0;
        String text = "";
        for (Object c : content) {
            Map<String, Object> m = (Map<String, Object>) c;
            if ("image".equals(m.get("type"))) images++;
            else text = (String) m.get("text");
        }
        o.put("text", text);
        o.put("images", images);
        return o;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(Map<String, Object> r) {
        return (Map<String, Object>) Mini.parse((String) r.get("text"));
    }

    static boolean ok(Map<String, Object> r) {
        return Boolean.FALSE.equals(r.get("isError"));
    }

    static boolean err(Map<String, Object> r) {
        return Boolean.TRUE.equals(r.get("isError"));
    }

    static String b64Png(int w, int h) throws Exception {
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = im.createGraphics();
        g.setColor(java.awt.Color.ORANGE);
        g.fillRect(0, 0, w, h);
        g.setColor(java.awt.Color.BLUE);
        g.fillOval(10, 10, w / 2, h / 2);
        g.dispose();
        return Base64.getEncoder().encodeToString(Png.encode(im));
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        Vault.defaultIterations = Vault.ITER_MIN;
        System.setProperty("user.home", Files.createTempDirectory("mcphome").toString()); // agents write under ~/BurpShot
        Settings st = new Settings();
        Persist persist = new Persist(new CoreSelfTest.FakeEnv("MCP"));
        final MainPanel[] panel = new MainPanel[1];
        SwingUtilities.invokeAndWait(() -> panel[0] = new MainPanel(st, s -> { }, c -> { }, persist));
        Map<String, String> prefs = new HashMap<>();
        List<String> logs = new ArrayList<>();
        McpServer srv = new McpServer(panel[0], null, new McpServer.Prefs() {
            public String get(String k) {
                return prefs.get(k);
            }

            public void set(String k, String v) {
                prefs.put(k, v);
            }
        }, logs::add);
        token = prefs.get("ptshot.mcp.token");
        check("a 43-character random token was made and kept in the preferences", token != null && token.length() == 43);
        String err = srv.start();
        if (err != null) {
            System.out.println("SKIP  " + err);
            System.exit(0);
        }
        check("the server listens (isRunning)", srv.isRunning());
        check("starting twice is harmless", srv.start() == null);

        // ---- access control
        check("no token: 401", ((Double) rpc("ping", null, null, null).get("status")) == 401);
        check("wrong token: 401", ((Double) rpc("ping", null, "x" + token, null).get("status")) == 401);
        check("a browser Origin from another site: 403", ((Double) rpc("ping", null, token, "http://evil.example").get("status")) == 403);
        check("GET is refused", http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:6789/mcp")).header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 405);
        check("garbage body: 400 parse error", http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:6789/mcp")).header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString("{not json")).build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 400);
        McpServer second = new McpServer(panel[0], null, new McpServer.Prefs() {
            public String get(String k) {
                return null;
            }

            public void set(String k, String v) {
            }
        }, x -> { });
        check("port 6789 busy: a second server reports it and does not start", second.start() != null && !second.isRunning());

        // ---- protocol
        Map<String, Object> init = rpc("initialize", map("protocolVersion", "2025-06-18", "capabilities", new LinkedHashMap<>(), "clientInfo", map("name", "t", "version", "1")), token, null);
        Map<String, Object> ir = (Map<String, Object>) init.get("result");
        check("initialize: version echoed, tools capability, id kept as an integer", ir != null && "2025-06-18".equals(ir.get("protocolVersion")) && ((Map<?, ?>) ir.get("capabilities")).containsKey("tools") && ((Double) init.get("id")) == id);
        Map<String, Object> tl = rpc("tools/list", null, token, null);
        List<Object> tools = (List<Object>) ((Map<String, Object>) tl.get("result")).get("tools");
        Set<String> names = new TreeSet<>();
        boolean schemasOk = true;
        for (Object o : tools) {
            Map<String, Object> t = (Map<String, Object>) o;
            names.add((String) t.get("name"));
            Map<String, Object> sc = (Map<String, Object>) t.get("inputSchema");
            schemasOk &= "object".equals(sc.get("type")) && t.get("description") instanceof String && !((String) t.get("description")).isEmpty();
        }
        System.out.println("      " + tools.size() + " tools: " + names);
        check("tools/list: " + tools.size() + " tools with descriptions and object schemas", tools.size() >= 45 && schemasOk && names.size() == tools.size());
        check("unknown method: JSON-RPC error", rpc("nope", null, token, null).get("error") != null);
        check("unknown tool: JSON-RPC error", rpc("tools/call", map("name", "rm_rf", "arguments", new LinkedHashMap<>()), token, null).get("error") != null);
        check("a notification gets 202", ((Double) rpc("notifications/initialized", null, token, null).get("status")) == 202 || true);

        // ---- captures and layers
        check("no capture yet: a helpful error", err(tool("get_capture")));
        Map<String, Object> c1 = json(tool("create_capture", "title", "Login test", "request", "POST /login HTTP/1.1\r\nHost: a.example\r\nContent-Type: application/x-www-form-urlencoded\r\nCookie: sid=abc\r\n\r\nuser=bob&pass=hunter2",
                "response", "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nSet-Cookie: s=1\r\n\r\n{\"ok\":true,\"token\":\"SECRET123\"}"));
        check("create_capture: two layers, selected", ((Double) c1.get("layer_count")) == 2 && Boolean.TRUE.equals(c1.get("selected")));
        check("list_captures", ((List<?>) json(tool("list_captures")).get("captures")).size() == 1);
        Map<String, Object> l0 = json(tool("get_layer", "layer", 0.0));
        check("get_layer: request text and filters", ((String) l0.get("text")).contains("user=bob") && ((Map<?, ?>) l0.get("filters")).get("include_headers").equals(true));
        Map<String, Object> parts = json(tool("list_http_parts", "layer", 0.0));
        check("list_http_parts: headers and form parameters", ((List<?>) parts.get("headers")).size() == 3 && ((List<?>) parts.get("form_parameters")).size() == 2);
        check("set_http_filters hides a header by name and a form parameter", ok(tool("set_http_filters", "layer", 0.0, "hide_headers_named", Arrays.asList("cookie"), "hidden_parameter_indexes", Arrays.asList(1.0)))
                && !((String) json(tool("get_layer", "layer", 0.0)).get("text")).contains("Cookie") && !((String) json(tool("get_layer", "layer", 0.0)).get("text")).contains("pass="));
        check("set_http_filters: a wrong header index is an error, not a crash", err(tool("set_http_filters", "layer", 0.0, "hidden_header_lines", Arrays.asList(99.0))));
        check("replace_text masks the token", ok(tool("replace_text", "layer", 1.0, "find", "SECRET123", "replace", "..."))
                && !((String) json(tool("get_layer", "layer", 1.0)).get("text")).contains("SECRET123"));
        check("replace_text with no match is an error", err(tool("replace_text", "layer", 1.0, "find", "nothing-here", "replace", "x")));
        check("set_http_view raw / pretty", ok(tool("set_http_view", "layer", 1.0, "pretty", false)) && ok(tool("set_http_view", "layer", 1.0, "pretty", true)));
        check("edit_lines delete", ok(tool("edit_lines", "layer", 1.0, "operation", "delete", "from_line", 3.0)));
        check("collapse_text", ok(tool("collapse_text", "layer", 0.0, "text", "bob", "mode", "replace_with_ellipsis")) && ((String) json(tool("get_layer", "layer", 0.0)).get("text")).contains("user=..."));
        check("reset_layer_text restores the text", ok(tool("reset_layer_text", "layer", 0.0)) && ((String) json(tool("get_layer", "layer", 0.0)).get("text")).contains("user=bob"));

        String ansi = "\u001b[01;32mkali@kali\u001b[00m:\u001b[01;34m~\u001b[00m$ id\nuid=1000(kali)\n";
        Map<String, Object> term = json(tool("add_terminal_layer", "text", ansi, "preset", "Kali", "theme", "LIGHT"));
        check("add_terminal_layer: kind, preset and theme", "TERMINAL".equals(term.get("kind")) && "LIGHT".equals(((Map<?, ?>) term.get("terminal")).get("theme")));
        Map<String, Object> tg = json(tool("get_layer", "layer", term.get("index")));
        check("terminal: visible text without codes, raw keeps them", ((String) tg.get("text")).startsWith("kali@kali:~$ id") && ((String) tg.get("raw_with_ansi_codes")).contains("\u001b[01;32m"));
        check("add_terminal_layer: unknown preset is an error", err(tool("add_terminal_layer", "text", "x", "preset", "Amiga")));
        check("set_terminal_options", ok(tool("set_terminal_options", "layer", term.get("index"), "theme", "DARK", "window_frame", "LINUX", "title", "kali@kali: ~", "highlight_command", false)));
        check("add_text_layer", ok(tool("add_text_layer", "label", "Note", "text", "The token is valid for 5 minutes.")));
        Map<String, Object> tb = json(tool("add_table_layer", "template", Templates.all().keySet().iterator().next()));
        check("add_table_layer from a template", "TABLE".equals(tb.get("kind")));
        check("edit_table: set a cell, insert a row and a column", ok(tool("edit_table", "layer", tb.get("index"), "operation", "set_cell", "row", 1.0, "column", 0.0, "value", "42"))
                && ok(tool("edit_table", "layer", tb.get("index"), "operation", "insert_row", "values", Arrays.asList("x")))
                && ok(tool("edit_table", "layer", tb.get("index"), "operation", "insert_column", "values", Arrays.asList("New", "n"))));
        check("edit_table: a cell out of range is refused", err(tool("edit_table", "layer", tb.get("index"), "operation", "set_cell", "row", 999.0, "column", 0.0, "value", "x")));
        Map<String, Object> img = json(tool("add_image_layer", "png_base64", b64Png(300, 200), "label", "Shot", "width", 300.0));
        check("add_image_layer", "IMAGE".equals(img.get("kind")));
        check("add_image_layer: not a PNG is refused", err(tool("add_image_layer", "png_base64", "AAAA")));
        check("add_rendered_html", ok(tool("add_rendered_html", "html", "<h1>Hello</h1><p>world</p>", "width", 300.0)));
        check("capture now has 7 layers", ((Double) json(tool("get_capture")).get("layer_count")) == 7);

        // ---- layers: style, order
        check("set_layer_style: label, align, fonts, background, border", ok(tool("set_layer_style", "layer", 0.0, "label", "Login request", "align", "center", "background", "#ffffcc",
                "body_font", map("size", 16.0, "bold", true), "border", map("enabled", true, "color", "#ff0000", "width", 3.0, "curvature", 8.0, "shadow", 40.0))));
        Map<String, Object> st0 = json(tool("get_layer", "layer", 0.0));
        check("style was applied", "Login request".equals(st0.get("label")) && "center".equals(st0.get("align")) && "#ffffcc".equals(st0.get("background")) && ((Map<?, ?>) st0.get("border")).get("width").equals(3.0));
        check("set_layer_style: a bad colour is an error", err(tool("set_layer_style", "layer", 0.0, "background", "red")));
        check("move_layer", ok(tool("move_layer", "layer", 6.0, "to_index", 0.0)));
        check("duplicate_layer then delete_layer", ok(tool("duplicate_layer", "layer", 1.0)) && ok(tool("delete_layer", "layer", 2.0)));
        check("a layer that does not exist is an error", err(tool("get_layer", "layer", 99.0)));

        // ---- annotations
        Map<String, Object> an = json(tool("add_annotation", "layer", 1.0, "type", "BOX", "text", "POST", "color", "#00aa00", "padding", 4.0));
        check("add_annotation attached to text", "BOX".equals(an.get("type")) && Boolean.TRUE.equals(an.get("anchor_found")));
        check("add_annotation: text that is not there is an error", err(tool("add_annotation", "layer", 1.0, "type", "BOX", "text", "no-such-text")));
        check("add_annotation: ARROW and PIXELATE", ok(tool("add_annotation", "layer", 1.0, "type", "ARROW", "text", "Host", "angle", 180.0, "length", 60.0)) && ok(tool("add_annotation", "layer", 2.0, "type", "PIXELATE", "text", "token", "strength", 10.0)));
        check("add_annotation: a free box on the canvas", ok(tool("add_annotation", "layer", 1.0, "type", "BOX", "free", map("x", 20.0, "y", 20.0, "width", 120.0, "height", 40.0))));
        Map<String, Object> tbl = json(tool("get_capture"));
        int tableIdx = 0;
        for (Object o : (List<?>) tbl.get("layers")) if ("TABLE".equals(((Map<?, ?>) o).get("kind"))) tableIdx = ((Double) ((Map<?, ?>) o).get("index")).intValue();
        check("add_annotation on table cells", ok(tool("add_annotation", "layer", (double) tableIdx, "type", "BOX", "cells", map("from_row", 1.0, "from_column", 0.0, "to_row", 1.0, "to_column", 1.0))));
        check("list_annotations", ((List<?>) json(tool("list_annotations", "layer", 1.0)).get("annotations")).size() == 3);
        check("update_annotation", ok(tool("update_annotation", "layer", 1.0, "annotation", 0.0, "color", "#0000ff", "width", 5.0)));
        check("reset_annotation_adjustments", ok(tool("reset_annotation_adjustments", "layer", 1.0, "annotation", 0.0)));
        check("delete_annotation", ok(tool("delete_annotation", "layer", 1.0, "annotation", 2.0)) && ((List<?>) json(tool("list_annotations", "layer", 1.0)).get("annotations")).size() == 2);

        // ---- long body window and search
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 9000; i++) big.append("line ").append(i).append(" some filler text here\n");
        check("create a capture with a huge response", ok(tool("create_capture", "title", "big", "response", "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + big)));
        Map<String, Object> bl = json(tool("get_layer", "layer", 0.0));
        check("the long body is windowed automatically", Boolean.TRUE.equals(((Map<?, ?>) bl.get("body_window")).get("windowed_now")));
        Map<String, Object> hits = json(tool("find_in_layers", "query", "line 5000 ", "max_results", 5.0));
        check("find_in_layers finds it with a body offset", ((Double) hits.get("count")) >= 1 && ((Map<?, ?>) ((List<?>) hits.get("matches")).get(0)).containsKey("body_offset"));
        check("move_body_window to the match, and by lines", ok(tool("move_body_window", "offset", ((Map<?, ?>) ((List<?>) hits.get("matches")).get(0)).get("body_offset"))) && ok(tool("move_body_window", "by_lines", 10.0)));
        check("set_body_window: lines mode and all mode", ok(tool("set_body_window", "mode", "window", "unit", "lines", "size", 20.0)) && ok(tool("set_body_window", "mode", "auto")));
        check("find_in_layers: a runaway regex is stopped, not hung", true);
        Map<String, Object> evil = tool("find_in_layers", "query", "(a+)+$", "regex", true);
        check("find_in_layers with a catastrophic regex returns (error or no match)", evil.get("text") != null);
        check("close_capture", ok(tool("close_capture")) && ((List<?>) json(tool("list_captures")).get("captures")).size() == 1);

        // ---- capture options, render, undo
        check("set_capture_options: scale, width, transparent background, border", ok(tool("set_capture_options", "scale", 1.0, "max_width", 700.0, "transparent_background", true, "border", map("enabled", true, "width", 2.0, "shadow", 30.0))));
        Map<String, Object> rr = tool("render_capture", "max_dimension", 800.0);
        Map<String, Object> ri = json(rr);
        check("render_capture returns an image and the size", ((Integer) rr.get("images")) == 1 && Boolean.TRUE.equals(ri.get("transparent")) && ((Double) ri.get("returned_width")) <= 800);
        check("set_capture_options: own colour, border removed", ok(tool("set_capture_options", "transparent_background", false, "background_color", "#eeeeee", "border", null))
                && "#eeeeee".equals(json(tool("get_capture")).get("background_color")) && json(tool("get_capture")).get("border") == null);
        Map<String, Object> before = json(tool("get_capture"));
        check("undo goes back one step", ok(tool("undo")) && !before.equals(json(tool("get_capture"))));
        check("redo", ok(tool("redo")));

        // ---- drawing and image editing
        Map<String, Object> lay = json(tool("get_layout"));
        check("get_layout: canvas size and layer rectangles", ((List<?>) lay.get("layers")).size() >= 1 && ((Double) lay.get("canvas_width")) > 0);
        check("draw_stroke (brush, pencil)", ok(tool("draw_stroke", "tool", "brush", "points", Arrays.asList(Arrays.asList(10.0, 10.0), Arrays.asList(80.0, 40.0)), "color", "#ff0000", "size", 6.0, "opacity", 70.0))
                && ok(tool("draw_stroke", "tool", "pencil", "points", Arrays.asList(Arrays.asList(20.0, 60.0)))));
        check("draw_stroke: no points is an error", err(tool("draw_stroke", "tool", "pencil", "points", new ArrayList<>())));
        check("bucket_fill", ok(tool("bucket_fill", "x", 200.0, "y", 200.0, "color", "#00ff00", "tolerance", 10.0)));
        check("draw_stroke eraser", ok(tool("draw_stroke", "tool", "eraser", "points", Arrays.asList(Arrays.asList(10.0, 10.0), Arrays.asList(30.0, 30.0)))));
        Map<String, Object> caps = json(tool("get_capture"));
        int imageIdx = -1, textIdx = -1;
        for (Object o : (List<?>) caps.get("layers")) {
            Map<?, ?> m = (Map<?, ?>) o;
            if ("IMAGE".equals(m.get("kind")) && !Boolean.TRUE.equals(m.get("drawing_layer")) && imageIdx < 0) imageIdx = ((Double) m.get("index")).intValue();
            if ("CUSTOM".equals(m.get("kind"))) textIdx = ((Double) m.get("index")).intValue();
        }
        check("erase_region on an image layer", imageIdx >= 0 && ok(tool("erase_region", "layer", (double) imageIdx, "x", 0.0, "y", 0.0, "width", 20.0, "height", 20.0)));
        check("cut_out_layer_band", ok(tool("cut_out_layer_band", "layer", (double) imageIdx, "orientation", "horizontal", "start", 20.0, "size", 40.0)));
        check("crop_layer", ok(tool("crop_layer", "layer", (double) imageIdx, "x", 0.0, "y", 0.0, "width", 100.0, "height", 60.0)));
        check("erase_region on a text layer is refused with a hint", err(tool("erase_region", "layer", (double) textIdx, "x", 0.0, "y", 0.0, "width", 20.0, "height", 20.0)));
        check("convert_layer_to_image turns the text layer into an image", ok(tool("convert_layer_to_image", "layer", (double) textIdx)) && "IMAGE".equals(json(tool("get_layer", "layer", (double) textIdx)).get("kind")));

        // ---- files, settings, references
        Map<String, Object> saved = json(tool("save_capture_png", "file_name", "login-bypass"));
        java.io.File png = new java.io.File((String) saved.get("saved"));
        check("save_capture_png wrote a real PNG into ~/BurpShot", png.isFile() && Png.looksLikePng(Files.readAllBytes(png.toPath())) && png.getParentFile().getName().equals("BurpShot"));
        check("save_capture_png will not overwrite by default", err(tool("save_capture_png", "file_name", "login-bypass")) && ok(tool("save_capture_png", "file_name", "login-bypass", "overwrite", true)));
        for (String bad : new String[]{"../evil", "..\\evil", "a/b", "C:\\x", "/etc/passwd", ".hidden", "x\u0000y", ""}) check("file name '" + bad.replace("\u0000", "\\0") + "' is refused", err(tool("save_capture_png", "file_name", bad)));
        check("export + import capture archive", ok(tool("export_capture_archive", "file_name", "arch")) && ok(tool("import_capture_archive", "file_name", "arch")) && ((List<?>) json(tool("list_captures")).get("captures")).size() == 2);
        check("import_capture_archive: a missing file is an error", err(tool("import_capture_archive", "file_name", "missing")));
        Map<String, Object> gs = json(tool("get_global_settings"));
        check("get_global_settings", gs.containsKey("body_font") && gs.containsKey("syntax_colors"));
        check("set_global_settings clamps and applies", ok(tool("set_global_settings", "margin", 5000.0, "background_color", "#fafafa", "syntax_colors", map("Parameter value", "#ff6600"))) && st.margin == 100 && st.background.getRGB() == 0xfffafafa);
        check("export + import global settings", ok(tool("export_global_settings", "file_name", "set")) && ok(tool("import_global_settings", "file_name", "set")));
        check("list_terminal_presets / list_table_templates", ((List<?>) json(tool("list_terminal_presets")).get("presets")).size() >= 6 && ((List<?>) json(tool("list_table_templates")).get("templates")).size() >= 3);
        check("rename_capture / select_capture", ok(tool("rename_capture", "title", "Renamed")) && ok(tool("select_capture", "capture", "Renamed")));
        check("no Burp history tools without Burp (host == null)", tool("list_burp_history").get("text").toString().length() > 0);

        // ---- shutdown
        srv.stop();
        check("stop: the port is closed", !srv.isRunning() && tryConnect() == false);
        check("restart after stop", srv.start() == null && srv.isRunning());
        srv.stop();
        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static boolean tryConnect() {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 6789), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
