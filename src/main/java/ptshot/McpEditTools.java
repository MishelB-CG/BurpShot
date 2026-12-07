package ptshot;

import ptshot.McpJson.Args;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ptshot.McpJson.*;
import static ptshot.McpTools.CAPTURE;
import static ptshot.McpTools.LAYER;

/** MCP tools that edit what a layer shows: its text, HTTP filters and body window, terminal options, table cells, search. */
final class McpEditTools {
    private McpEditTools() {}

    private static final Pattern HDR_PREFIX = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]+:\\s*");
    private static final Block.Kind[] TEXTUAL = {Block.Kind.REQUEST, Block.Kind.RESPONSE, Block.Kind.CUSTOM, Block.Kind.TERMINAL};

    static void register(McpTools t) {
        registerText(t);
        registerHttp(t);
        registerTerminal(t);
        registerTable(t);
    }

    // ------------------------------------------------------------------ text
    private static void registerText(McpTools t) {
        t.add("set_layer_text", "Replace the whole text of a Request / Response / text / terminal layer. For a terminal layer ANSI colour codes (the ESC character, or the symbol ␛) are kept and drawn. Use this to edit manually what the layer shows.", false,
                schema(new String[]{"text"}, "capture", CAPTURE, "layer", LAYER, "text", str("The new text.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "it has no text (use edit_table for tables)", TEXTUAL);
                    String txt = McpTools.text(a, "text");
                    cp.agent(b, () -> {
                        setText(b, txt);
                        return null;
                    });
                    return t.layerInfo(cp, b, false);
                });

        t.add("replace_text", "Find and replace in a layer's text (e.g. mask a token with '...' or fix a value). Plain text by default, or a regular expression with $1 groups.", false,
                schema(new String[]{"find", "replace"}, "capture", CAPTURE, "layer", LAYER, "find", str("Text (or regex) to find."), "replace", str("Replacement text."),
                        "regex", bool("Treat 'find' as a regular expression (default false)."), "case_sensitive", bool("Default true."),
                        "all", bool("Replace every match (default true); false = only the first.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "it has no text", TEXTUAL);
                    boolean term = b.kind == Block.Kind.TERMINAL;
                    String src = term ? b.raw : b.text;
                    String find = a.str("find");
                    if (find.isEmpty()) throw new IllegalArgumentException("'find' is empty");
                    Pattern p = McpTools.regex(a.bool("regex", false) ? find : Pattern.quote(find), a.bool("case_sensitive", true));
                    String rep = a.bool("regex", false) ? a.str("replace") : Matcher.quoteReplacement(a.str("replace"));
                    Matcher m = p.matcher(new McpTools.TimedSeq(src, 2000));
                    StringBuilder sb = new StringBuilder();
                    int n = 0;
                    boolean all = a.bool("all", true);
                    while (m.find()) {
                        n++;
                        try {
                            m.appendReplacement(sb, rep);
                        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
                            throw new IllegalArgumentException("bad replacement: " + e.getMessage());
                        }
                        if (!all) break;
                    }
                    if (n == 0) throw new IllegalArgumentException("'find' does not occur in the layer's text");
                    m.appendTail(sb);
                    if (sb.length() > McpTools.MAX_TEXT) throw new IllegalArgumentException("the result would be too long");
                    final String out = sb.toString();
                    final int count = n;
                    cp.agent(b, () -> {
                        setText(b, out);
                        return null;
                    });
                    return map("replacements", count, "layer", t.layerInfo(cp, b, false));
                });

        t.add("edit_lines", "Delete, collapse into '...', or keep only a range of lines of a Request / Response / text layer (the right-click edit actions). Lines are 1-based over the layer's text. 'keep_only' on a request / response works on the body: the status line and headers stay.", false,
                schema(new String[]{"operation", "from_line"}, "capture", CAPTURE, "layer", LAYER,
                        "operation", enumOf("What to do with the lines.", "delete", "collapse", "keep_only"),
                        "from_line", integer("First line (1-based)."), "to_line", integer("Last line, inclusive (default: from_line).")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "line editing works on request / response / text layers (use set_layer_text for terminals)", Block.Kind.REQUEST, Block.Kind.RESPONSE, Block.Kind.CUSTOM);
                    String all = b.text.replace("\r\n", "\n");
                    int total = 1;
                    for (int i = 0; i < all.length(); i++) if (all.charAt(i) == '\n') total++;
                    int from = a.integer("from_line", 1, total, 1), to = a.integer("to_line", from, total, from);
                    int s = 0;
                    for (int i = 1; i < from; i++) s = all.indexOf('\n', s) + 1;
                    int e = s;
                    for (int i = from; i <= to; i++) {
                        int nl = all.indexOf('\n', e);
                        e = nl < 0 ? all.length() : nl;
                        if (i < to) e++;
                    }
                    int mode = "delete".equals(a.word("operation", "delete", "collapse", "keep_only")) ? 0 : "collapse".equals(a.word("operation", "delete", "collapse", "keep_only")) ? 1 : 2;
                    int bs = 0;
                    if (mode == 2 && b.isHttp()) {
                        String[] hb = Block.splitBody(all);
                        if (!hb[0].isEmpty()) {
                            bs = Math.min(hb[0].length() + 2, all.length());
                            if (e <= bs - 1 || bs >= all.length()) throw new IllegalArgumentException("keep_only works on the body: the status line and headers are left alone. Choose body lines (use delete / collapse or set_http_filters for headers).");
                            s = Math.max(s, bs);
                        }
                    }
                    String tt = all.substring(bs);
                    s -= bs;
                    e -= bs;
                    int ls = tt.lastIndexOf('\n', s - 1) + 1;
                    int le = tt.indexOf('\n', e);
                    if (le < 0) le = tt.length();
                    String pre = tt.substring(0, ls), mid = tt.substring(ls, le), post = le < tt.length() ? tt.substring(le + 1) : "";
                    String out = mode == 0 ? pre + post : mode == 1 ? pre + "..." + (post.isEmpty() ? "" : "\n" + post)
                            : (pre.trim().isEmpty() ? "" : "...\n") + mid + (post.trim().isEmpty() ? "" : "\n...");
                    final String result = all.substring(0, bs) + out;
                    cp.agent(b, () -> {
                        setText(b, result);
                        return null;
                    });
                    return t.layerInfo(cp, b, false);
                });

        t.add("collapse_text", "Collapse the surroundings of a piece of text: 'replace_with_ellipsis' turns the text itself into '...'; 'keep_only_in_line' keeps just that text in its line with '...' before / after (a header name stays). Works on request / response / text layers.", false,
                schema(new String[]{"text", "mode"}, "capture", CAPTURE, "layer", LAYER, "text", str("The exact text."), "occurrence", integer("Which occurrence, 0-based (default 0)."),
                        "mode", enumOf("What to do.", "replace_with_ellipsis", "keep_only_in_line")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "this works on request / response / text layers", Block.Kind.REQUEST, Block.Kind.RESPONSE, Block.Kind.CUSTOM);
                    String all = b.text, needle = a.str("text");
                    int s = nth(all, needle, a.integer("occurrence", 0, 100000, 0));
                    int e = s + needle.length();
                    String out;
                    if ("replace_with_ellipsis".equals(a.word("mode", "replace_with_ellipsis", "keep_only_in_line"))) {
                        out = all.substring(0, s) + "..." + all.substring(e);
                    } else {
                        int ls = all.lastIndexOf('\n', s - 1) + 1, le = all.indexOf('\n', s);
                        if (le < 0) le = all.length();
                        e = Math.min(e, le);
                        String line = all.substring(ls, le);
                        int rs = s - ls, re = e - ls;
                        Matcher m = HDR_PREFIX.matcher(line);
                        int keep = (m.find() && m.end() <= rs) ? m.end() : 0;
                        String before = line.substring(keep, rs), after = line.substring(re);
                        out = all.substring(0, ls) + line.substring(0, keep) + (before.isEmpty() ? "" : "...") + line.substring(rs, re) + (after.isEmpty() ? "" : "...") + all.substring(le);
                    }
                    final String result = out;
                    cp.agent(b, () -> {
                        setText(b, result);
                        return null;
                    });
                    return t.layerInfo(cp, b, false);
                });

        t.add("reset_layer_text", "Throw away manual edits of a Request / Response layer and rebuild its text from the captured message with the current filters.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers can be reset", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    cp.agent(b, () -> {
                        String g = b.generate();
                        b.setFullText(g);
                        b.genText = g;
                        return null;
                    });
                    return t.layerInfo(cp, b, false);
                });

        t.add("find_in_layers", "Search the text of the layers (the Ctrl+F search, over the whole body even when a long body is shown as a window). Returns where each match is so you can annotate or move the body window to it.", true,
                schema(new String[]{"query"}, "capture", CAPTURE, "layer", integer("Only this layer (default: all layers)."), "query", str("Text or regular expression."),
                        "regex", bool(null), "case_sensitive", bool(null), "max_results", integer("1-200, default 50.")), a -> {
                    CapturePanel cp = t.capture(a);
                    String q = a.str("query");
                    if (q.isEmpty()) throw new IllegalArgumentException("'query' is empty");
                    Pattern p = McpTools.regex(a.bool("regex", false) ? q : Pattern.quote(q), a.bool("case_sensitive", false));
                    int max = a.integer("max_results", 1, 200, 50);
                    List<Object> hits = new ArrayList<>();
                    List<Block> bl = cp.blocks();
                    for (int li = 0; li < bl.size() && hits.size() < max; li++) {
                        Block b = bl.get(li);
                        if (a.given("layer") && li != a.integer("layer")) continue;
                        if (b.kind == Block.Kind.IMAGE) continue;
                        String hay;
                        if (b.kind == Block.Kind.TABLE) {
                            StringBuilder sb = new StringBuilder();
                            for (List<String> r : b.rows) sb.append(String.join("\t", r)).append('\n');
                            hay = sb.toString();
                        } else {
                            hay = b.text;
                        }
                        int headLen = b.isHttp() ? Block.splitBody(hay)[0].length() + 2 : 0;
                        Matcher m = p.matcher(new McpTools.TimedSeq(hay, 2000));
                        while (m.find() && hits.size() < max) {
                            int s = m.start();
                            int ls = hay.lastIndexOf('\n', s - 1) + 1, le = hay.indexOf('\n', s);
                            if (le < 0) le = hay.length();
                            int line = 1;
                            for (int i = 0; i < ls; i++) if (hay.charAt(i) == '\n') line++;
                            String snip = hay.substring(ls, le);
                            if (snip.length() > 200) snip = snip.substring(Math.max(0, s - ls - 80), Math.min(snip.length(), s - ls + 120));
                            Map<String, Object> h = map("layer", li, "kind", b.kind.name(), "line", line, "column", s - ls + 1, "match", m.group(), "snippet", snip);
                            if (b.isHttp() && s >= headLen && headLen > 2) h.put("body_offset", s - headLen);
                            else if (b.isHttp() && headLen <= 2) h.put("body_offset", s);
                            hits.add(h);
                            if (m.end() == m.start()) {
                                if (m.end() >= hay.length()) break;
                                m.region(m.end() + 1, hay.length());
                            }
                        }
                    }
                    return map("matches", hits, "count", hits.size());
                });
    }

    /** Sets the text of a layer from outside the editor: the capture is regenerated on the next render. */
    static void setText(Block b, String txt) {
        if (b.kind == Block.Kind.TERMINAL) {
            String raw = Term.unshow(cleanTerm(txt)).replace("\r\n", "\n");
            b.raw = raw;
            b.text = Term.strip(raw);
        } else {
            b.setFullText(McpTools.clean(txt));
        }
    }

    /** Like {@link McpTools#clean} but keeps the ESC character (colour codes). */
    static String cleanTerm(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t' && c != 0x1b) || c == 0x7f || c == 0xFFFD) sb.append('.');
            else sb.append(c);
        }
        return sb.toString();
    }

    /** A required index that must lie in 0..max (no silent clamping: a wrong cell must not be edited). */
    private static int idx(Args a, String k, int max) {
        if (!a.given(k)) throw new IllegalArgumentException("'" + k + "' is required");
        int v = a.integer(k);
        if (v < 0 || v > max) throw new IllegalArgumentException("'" + k + "' must be 0.." + max);
        return v;
    }

    private static int nth(String hay, String needle, int occurrence) {
        if (needle.isEmpty()) throw new IllegalArgumentException("'text' is empty");
        int idx = -1, from = 0;
        for (int i = 0; i <= occurrence; i++) {
            idx = hay.indexOf(needle, from);
            if (idx < 0) throw new IllegalArgumentException("the text occurs only " + i + " time(s) in the layer");
            from = idx + 1;
        }
        return idx;
    }

    // ------------------------------------------------------------------ HTTP: filters, Pretty / Raw, body window
    private static void registerHttp(McpTools t) {
        t.add("list_http_parts", "The pieces of a Request / Response layer that filters can hide: header lines (with the indexes set_http_filters expects) and form parameters.", true,
                schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers have headers", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    List<String> hl = b.headLines();
                    List<Object> hs = new ArrayList<>();
                    for (int i = 1; i < hl.size(); i++) hs.add(map("index", i, "line", hl.get(i), "hidden", b.hiddenHeaders.contains(i)));
                    List<Object> ps = null;
                    List<String> fp = b.formParams();
                    if (fp != null) {
                        ps = new ArrayList<>();
                        for (int i = 0; i < fp.size(); i++) ps.add(map("index", i, "parameter", fp.get(i), "hidden", b.hiddenParams.contains(i)));
                    }
                    return map("first_line", hl.isEmpty() ? "" : hl.get(0), "headers", hs, "form_parameters", ps, "content_type", b.headerValue("content-type"),
                            "captured_body_chars", b.bodyText().length());
                });

        t.add("set_http_filters", "The Filters of a Request / Response layer: first line, headers, body, body length cap, hidden header lines and hidden form parameters. The new filtered text is merged with manual edits already made (the edits win where they overlap) unless discard_edits is true.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER,
                        "include_first_line", bool(null), "include_headers", bool(null), "include_body", bool(null),
                        "max_body_chars", integer("Cut the body after this many characters (0 = no cut)."),
                        "hidden_header_lines", arr(integer(null), "Replace the set of hidden header lines (indexes from list_http_parts)."),
                        "hide_headers_named", arr(str(null), "Additionally hide every header with one of these names (case-insensitive)."),
                        "hidden_parameter_indexes", arr(integer(null), "Replace the set of hidden form parameters (indexes from list_http_parts)."),
                        "show_everything", bool("Reset: show all headers and parameters first."),
                        "discard_edits", bool("Throw manual edits away instead of merging (default false).")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers have filters", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    final String[] note = {null};
                    cp.agent(b, () -> {
                        if (a.bool("show_everything", false)) {
                            b.hiddenHeaders.clear();
                            b.hiddenParams.clear();
                        }
                        b.incFirst = a.bool("include_first_line", b.incFirst);
                        b.incHeaders = a.bool("include_headers", b.incHeaders);
                        b.incBody = a.bool("include_body", b.incBody);
                        b.maxBodyChars = a.integer("max_body_chars", 0, 100_000_000, b.maxBodyChars);
                        List<String> hl = b.headLines();
                        if (a.given("hidden_header_lines")) {
                            b.hiddenHeaders.clear();
                            for (Object o : a.list("hidden_header_lines")) {
                                int i = o instanceof Number ? ((Number) o).intValue() : -1;
                                if (i < 1 || i >= hl.size()) throw new IllegalArgumentException("header line " + o + " does not exist (1.." + (hl.size() - 1) + ")");
                                b.hiddenHeaders.add(i);
                            }
                        }
                        if (a.given("hide_headers_named")) {
                            Set<String> names = new LinkedHashSet<>();
                            for (Object o : a.list("hide_headers_named")) if (o instanceof String) names.add(((String) o).trim().toLowerCase(Locale.ROOT));
                            for (int i = 1; i < hl.size(); i++) {
                                int c = hl.get(i).indexOf(':');
                                if (c > 0 && names.contains(hl.get(i).substring(0, c).trim().toLowerCase(Locale.ROOT))) b.hiddenHeaders.add(i);
                            }
                        }
                        if (a.given("hidden_parameter_indexes")) {
                            b.hiddenParams.clear();
                            List<String> fp = b.formParams();
                            for (Object o : a.list("hidden_parameter_indexes")) {
                                int i = o instanceof Number ? ((Number) o).intValue() : -1;
                                if (fp == null || i < 0 || i >= fp.size()) throw new IllegalArgumentException("form parameter " + o + " does not exist");
                                b.hiddenParams.add(i);
                            }
                        }
                        note[0] = applyFilters(b, a.bool("discard_edits", false));
                        return null;
                    });
                    Map<String, Object> m = t.layerInfo(cp, b, true);
                    if (note[0] != null) m.put("note", note[0]);
                    return m;
                });

        t.add("set_http_view", "Pretty or Raw view of a Request / Response body (re-indents JSON, XML, HTML, JavaScript and CSS, or compacts them). Only the body is re-formatted, so manual edits survive.", false,
                schema(new String[]{"pretty"}, "capture", CAPTURE, "layer", LAYER, "pretty", bool("true = Pretty, false = Raw.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers have a Pretty / Raw view", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    boolean to = a.bool("pretty", true);
                    cp.agent(b, () -> {
                        if (to == b.pretty) return null;
                        b.pretty = to;
                        String ct = b.headerValue("content-type");
                        String[] hb = Block.splitBody(b.text);
                        String body = hb[1];
                        int oldLen = Math.max(1, body.length());
                        if (!body.trim().isEmpty()) body = to ? Pretty.format(body, ct) : Pretty.compact(body, ct);
                        String text = hb[0].isEmpty() ? body : body.isEmpty() ? hb[0] : hb[0] + "\n\n" + body;
                        b.viewOffset = (int) ((long) b.viewOffset * Math.max(1, body.length()) / oldLen);
                        b.setFullText(text);
                        b.genText = b.generate();
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("set_body_window", "Long bodies are shown as a window (slice) so the screenshot stays readable: choose automatic (only very long bodies), show everything (up to 5 MB), or always a window of N characters / lines at an offset.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER, "mode", enumOf("auto, all or window.", "auto", "all", "window"),
                        "unit", enumOf("Window size unit.", "chars", "lines"), "size", integer("Window size: 10-200000 characters or 1-5000 lines."),
                        "offset", integer("Where the window starts, in characters from the start of the body.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers have a body window", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    cp.agent(b, () -> {
                        String mode = a.word("mode", "auto", "all", "window");
                        String unit = a.word("unit", "chars", "lines");
                        if (unit != null) b.viewUnit = unit.equals("chars") ? 0 : 1;
                        if (a.given("size")) b.viewSize = b.viewUnit == 0 ? a.integer("size", 10, Block.MAX_WINDOW_CHARS, b.viewSize) : a.integer("size", 1, Block.MAX_WINDOW_LINES, b.viewSize);
                        if (a.given("offset")) b.viewOffset = a.integer("offset", 0, 100_000_000, 0);
                        if (mode != null) {
                            if (mode.equals("all") && b.bodyLength() > Block.SHOW_ALL_MAX) throw new IllegalArgumentException("The body is longer than " + Block.SHOW_ALL_MAX + " characters; it can only be shown as a window.");
                            b.viewOn = mode.equals("auto") ? -1 : mode.equals("all") ? 0 : 1;
                        }
                        b.viewOffset = Math.max(0, Math.min(b.viewOffset, Math.max(0, b.bodyLength() - 1)));
                        b.invalidateWindow();
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });

        t.add("move_body_window", "Move the window over a long body: to a character offset, by a number of lines, or to a line of the body (find_in_layers gives body_offset for matches).", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER, "offset", integer("Absolute body offset in characters."), "by_lines", integer("Move this many lines (negative = up)."),
                        "go_to_line", integer("Start at this body line (1-based).")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "only request / response layers have a body window", Block.Kind.REQUEST, Block.Kind.RESPONSE);
                    cp.agent(b, () -> {
                        int n = b.bodyLength(), off = b.viewOffset;
                        if (a.given("go_to_line")) {
                            off = b.lineStartOffset(a.integer("go_to_line", 1, 100_000_000, 1));
                            if (off < 0) throw new IllegalArgumentException("the body has fewer lines");
                        } else if (a.given("by_lines")) {
                            off = b.moveByLines(off, a.integer("by_lines", -1_000_000, 1_000_000, 0));
                        } else if (a.given("offset")) {
                            off = a.integer("offset", 0, 100_000_000, 0);
                        } else {
                            throw new IllegalArgumentException("give 'offset', 'by_lines' or 'go_to_line'");
                        }
                        if (b.viewOn == 0) b.viewOn = -1; // moving a window implies one
                        b.viewOffset = Math.max(0, Math.min(off, Math.max(0, n - 1)));
                        b.invalidateWindow();
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });
    }

    /** A filter changed: the new filtered text is merged with manual edits (the edits win where both touch the same lines). */
    static String applyFilters(Block b, boolean discardEdits) {
        String base = b.genText;
        String generated = b.generate();
        String merged = generated, note = null;
        if (!discardEdits && base != null && !b.text.equals(generated)) {
            Merge3.Result r = Merge3.merge(base, b.text, generated);
            if (r == null) {
                merged = b.text;
                note = "The manual edits are too extensive to combine with this filter automatically: the edits were kept and the text was not rebuilt. Use discard_edits=true or reset_layer_text to apply the filter.";
            } else {
                merged = r.text;
                if (!merged.equals(generated)) note = r.conflicts > 0 ? "Filter applied; manual edits were kept (" + r.conflicts + " filter change(s) skipped where they touched the same lines)." : "Filter applied on top of the manual edits.";
            }
        }
        b.setFullText(merged);
        b.genText = generated;
        return note;
    }

    // ------------------------------------------------------------------ terminal
    private static void registerTerminal(McpTools t) {
        t.add("set_terminal_options", "Look of a terminal layer: colour scheme, dark / light theme, window frame and title, colours, and the command / indentation highlighting. Choosing a scheme or theme takes over its colours (like the Terminal bar) before the other options are applied.", false,
                schema(NONE, "capture", CAPTURE, "layer", LAYER, "preset", str("Scheme name (list_terminal_presets)."), "theme", enumOf(null, "DARK", "LIGHT"),
                        "window_frame", enumOf("Title bar style.", "NONE", "WINDOWS", "MAC", "LINUX"), "title", str("Window title."),
                        "background_color", color("Terminal background."), "text_color", color("Default text colour."),
                        "palette", arr(color(null), "The 16 ANSI colours (index 0-15); null = the scheme's."),
                        "accent_colors", obj("Colours of the command and the indentation levels; null = the scheme's.", "command", color(null), "indent1", color(null), "indent2", color(null), "indent3", color(null)),
                        "highlight_command", bool("Draw the command after a prompt apart from its output."), "color_by_indentation", bool("Colour output lines by indentation level.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "this is only for terminal layers", Block.Kind.TERMINAL);
                    cp.agent(b, () -> {
                        String preset = a.str("preset", null);
                        if (preset != null && !Term.presets().containsKey(preset)) throw new IllegalArgumentException("unknown preset '" + preset + "'. See list_terminal_presets.");
                        String theme = a.word("theme", "DARK", "LIGHT");
                        if (preset != null || theme != null) McpLayerTools.applyScheme(b, preset != null ? preset : b.preset, theme != null ? theme : b.theme);
                        if (a.given("window_frame")) b.chrome = a.word("window_frame", "NONE", "WINDOWS", "MAC", "LINUX");
                        if (a.given("title")) b.title = McpLayerTools.cut(a.str("title"), 200);
                        if (a.given("background_color")) b.background = a.color("background_color", b.background);
                        if (a.given("text_color")) {
                            if (b.bodyFont == null) b.bodyFont = new FontSpec("Monospaced", 14, false, false, a.color("text_color", Color.BLACK));
                            else b.bodyFont.color = a.color("text_color", b.bodyFont.color);
                        }
                        if (a.has("palette")) {
                            if (a.isNull("palette")) b.palette = null;
                            else {
                                List<Object> l = a.list("palette");
                                if (l.size() != 16) throw new IllegalArgumentException("'palette' needs exactly 16 colours");
                                Color[] pal = new Color[16];
                                for (int i = 0; i < 16; i++) pal[i] = parseColor(String.valueOf(l.get(i)));
                                b.palette = pal;
                            }
                        }
                        if (a.has("accent_colors")) {
                            if (a.isNull("accent_colors")) b.accents = null;
                            else {
                                Args ac = a.obj("accent_colors");
                                Color[] cur = Term.accents(b).clone();
                                cur[0] = ac.color("command", cur[0]);
                                cur[1] = ac.color("indent1", cur[1]);
                                cur[2] = ac.color("indent2", cur[2]);
                                cur[3] = ac.color("indent3", cur[3]);
                                b.accents = cur;
                            }
                        }
                        b.cmdStyle = a.bool("highlight_command", b.cmdStyle);
                        b.indentColors = a.bool("color_by_indentation", b.indentColors);
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });
    }

    // ------------------------------------------------------------------ tables
    private static void registerTable(McpTools t) {
        t.add("edit_table", "Edit a table layer: replace all rows, set one cell, insert / delete a row or column. Row 0 is the header. Indexes are 0-based.", false,
                schema(new String[]{"operation"}, "capture", CAPTURE, "layer", LAYER,
                        "operation", enumOf("What to do.", "set_rows", "set_cell", "insert_row", "delete_row", "insert_column", "delete_column"),
                        "rows", arr(arr(str(null), null), "set_rows: all rows."), "row", integer("set_cell / insert_row (insert before; default end) / delete_row."),
                        "column", integer("set_cell / insert_column (insert before; default end) / delete_column."), "value", str("set_cell: the new cell text."),
                        "values", arr(str(null), "insert_row: the cells; insert_column: the cells top to bottom (first = header).")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "this is only for table layers", Block.Kind.TABLE);
                    cp.agent(b, () -> {
                        String op = a.word("operation", "set_rows", "set_cell", "insert_row", "delete_row", "insert_column", "delete_column");
                        int cols = McpTools.maxCols(b), rows = b.rows.size();
                        switch (op) {
                            case "set_rows": {
                                List<List<String>> nr = McpLayerTools.rowsOf(a.list("rows"));
                                b.rows.clear();
                                b.rows.addAll(nr);
                                break;
                            }
                            case "set_cell": {
                                int r = idx(a, "row", rows - 1), c = idx(a, "column", 49);
                                List<String> row = b.rows.get(r);
                                while (row.size() <= c) row.add("");
                                row.set(c, McpLayerTools.cut(McpTools.clean(a.str("value", "")), 2000));
                                break;
                            }
                            case "insert_row": {
                                if (rows >= 500) throw new IllegalArgumentException("a table has at most 500 rows");
                                List<String> nr = new ArrayList<>();
                                List<Object> v = a.list("values");
                                for (int i = 0; i < Math.max(1, cols); i++) nr.add(v != null && i < v.size() && v.get(i) != null ? McpLayerTools.cut(McpTools.clean(String.valueOf(v.get(i))), 2000) : "");
                                b.rows.add(a.given("row") ? idx(a, "row", rows) : rows, nr);
                                break;
                            }
                            case "delete_row": {
                                int r = idx(a, "row", rows - 1);
                                if (rows <= 1) throw new IllegalArgumentException("a table keeps at least one row");
                                b.rows.remove(r);
                                break;
                            }
                            case "insert_column": {
                                if (cols >= 50) throw new IllegalArgumentException("a table has at most 50 columns");
                                int at = a.given("column") ? idx(a, "column", cols) : cols;
                                List<Object> v = a.list("values");
                                for (int r = 0; r < b.rows.size(); r++) {
                                    List<String> row = b.rows.get(r);
                                    while (row.size() < cols) row.add("");
                                    String cell = v != null && r < v.size() && v.get(r) != null ? McpLayerTools.cut(McpTools.clean(String.valueOf(v.get(r))), 2000) : r == 0 ? "Column" : "";
                                    row.add(Math.min(at, row.size()), cell);
                                }
                                break;
                            }
                            default: { // delete_column
                                int c = idx(a, "column", cols - 1);
                                if (cols <= 1) throw new IllegalArgumentException("a table keeps at least one column");
                                for (List<String> row : b.rows) if (c < row.size()) row.remove(c);
                            }
                        }
                        return null;
                    });
                    return t.layerInfo(cp, b, true);
                });
    }
}
