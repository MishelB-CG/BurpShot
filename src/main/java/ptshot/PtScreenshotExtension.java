package ptshot;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.contextmenu.ContextMenuEvent;
import burp.api.montoya.ui.contextmenu.ContextMenuItemsProvider;
import burp.api.montoya.ui.hotkey.HotKey;
import burp.api.montoya.ui.hotkey.HotKeyContext;
import burp.api.montoya.ui.hotkey.HotKeyHandler;
import burp.api.montoya.utilities.CompressionType;
import java.awt.Component;
import java.awt.Font;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;

public class PtScreenshotExtension implements BurpExtension {
    private static final int MAX_CHARS = 200_000;
    /** Default shortcut for "Send to BurpShot". Ctrl+B is Burp's own Base64-encode, so this one is used; it can be changed in Burp's hotkey settings. */
    static final String HOTKEY = "Ctrl+Alt+B";
    private static final String HOTKEY_NAME = "BurpShot: Send to BurpShot";

    private MontoyaApi api;
    private MainPanel panel;
    private volatile McpServer mcp;
    private volatile boolean unloaded;
    /** One snapshot of the Proxy history serves all the calls of an interaction (each api.proxy().history() copies the whole list). */
    private List<burp.api.montoya.proxy.ProxyHttpRequestResponse> histCache;
    private long histAt;
    private List<burp.api.montoya.proxy.ProxyWebSocketMessage> wsCache;
    private long wsAt;
    private javax.swing.Timer histDrop;

    private synchronized List<burp.api.montoya.proxy.ProxyHttpRequestResponse> hist() {
        long now = System.nanoTime();
        if (histCache == null || now - histAt > 2_000_000_000L) {
            histCache = api.proxy().history();
            histAt = now;
        }
        if (histDrop == null) { // do not keep the snapshot (and the memory) once the interaction is over
            histDrop = new javax.swing.Timer(3000, e -> dropHist());
            histDrop.setRepeats(false);
        }
        histDrop.restart();
        return histCache;
    }

    private synchronized List<burp.api.montoya.proxy.ProxyWebSocketMessage> wsHist() {
        long now = System.nanoTime();
        if (wsCache == null || now - wsAt > 2_000_000_000L) {
            wsCache = api.proxy().webSocketHistory();
            wsAt = now;
        }
        if (histDrop == null) {
            histDrop = new javax.swing.Timer(3000, e -> dropHist());
            histDrop.setRepeats(false);
        }
        histDrop.restart();
        return wsCache;
    }

    private synchronized void dropHist() {
        histCache = null;
        wsCache = null;
    }

    @Override
    public void initialize(MontoyaApi api) {
        this.api = api;
        api.extension().setName("BurpShot, HTTP Evidence & Screenshot Note-Taking Tool");

        Settings st = new Settings();
        try {
            Font ef = api.userInterface().currentEditorFont();
            if (ef != null) {
                st.bodyFont = new FontSpec(ef.getFamily(), ef.getSize(), false, false, java.awt.Color.BLACK);
            }
        } catch (Throwable ignored) {
            // keep defaults
        }
        st.load(k -> api.persistence().preferences().getString(k));

        // where captures are kept: Burp project file (default) / this session / a folder, optionally encrypted (see Persist)
        final Persist.Env env = new Persist.Env() {
            public String projectName() {
                try {
                    String n = api.project().name();
                    return n == null ? "" : n;
                } catch (Throwable t) {
                    return "";
                }
            }

            public CaptureBackend projectBackend() {
                return new ProjectBackend(api.persistence().extensionData());
            }

            public String pref(String key) {
                try {
                    return api.persistence().preferences().getString(key);
                } catch (Throwable t) {
                    return null;
                }
            }

            public void setPref(String key, String value) {
                api.persistence().preferences().setString(key, value);
            }
        };
        final Persist store = new Persist(env);

        SwingUtilities.invokeLater(() -> {
            if (unloaded) return; // unloaded before the window was built: start nothing
            panel = new MainPanel(st, s -> {
                for (Map.Entry<String, String> e : s.toMap().entrySet()) {
                    api.persistence().preferences().setString("ptshot." + e.getKey(), e.getValue());
                }
            }, c -> api.userInterface().applyThemeToComponent(c), store);
            api.userInterface().applyThemeToComponent(panel);
            api.userInterface().registerSuiteTab("BurpShot", panel);
            try { // the global settings live in Burp's own Settings window (search for "BurpShot")
                api.userInterface().registerSettingsPanel(new burp.api.montoya.ui.settings.SettingsPanel() {
                    @Override
                    public javax.swing.JComponent uiComponent() {
                        return panel.settingsComponent();
                    }

                    @Override
                    public java.util.Set<String> keywords() {
                        return new java.util.HashSet<>(java.util.Arrays.asList("BurpShot", "screenshot", "evidence", "font", "colour", "color", "terminal", "capture"));
                    }
                });
                panel.setSettingsOpener(() -> api.userInterface().openSettingsWindow());
            } catch (Throwable t) { // an older Burp: the settings stay in the dialog
                api.logging().logToError("BurpShot: could not add the settings page to Burp's Settings window: " + t);
            }
            try { // AI agent access over MCP: off until the user switches it on (the choice is remembered)
                mcp = new McpServer(panel, new McpTools.Host() {
                    public int historySize() {
                        return hist().size();
                    }

                    public List<McpTools.HistoryItem> history(int from, int count, String urlRegex) {
                        java.util.regex.Pattern pat = urlRegex == null || urlRegex.isEmpty() ? null : McpTools.regex(urlRegex, false);
                        List<McpTools.HistoryItem> out = new ArrayList<>();
                        List<burp.api.montoya.proxy.ProxyHttpRequestResponse> all = hist();
                        for (int i = Math.max(0, from); i < all.size() && out.size() < count; i++) {
                            McpTools.HistoryItem h = describe(all.get(i), i, false);
                            if (pat != null && !pat.matcher(new McpTools.TimedSeq(h.url, 1000)).find()) continue;
                            out.add(h);
                        }
                        return out;
                    }

                    public int webSocketSize() {
                        return wsHist().size();
                    }

                    public List<McpTools.WsItem> webSocketHistory(int from, int count, String urlRegex) {
                        java.util.regex.Pattern pat = urlRegex == null || urlRegex.isEmpty() ? null : McpTools.regex(urlRegex, false);
                        List<McpTools.WsItem> out = new ArrayList<>();
                        List<burp.api.montoya.proxy.ProxyWebSocketMessage> all = wsHist();
                        for (int i = Math.max(0, from); i < all.size() && out.size() < count; i++) {
                            McpTools.WsItem w = describeWs(all.get(i), i, false);
                            if (pat != null && !pat.matcher(new McpTools.TimedSeq(w.url, 1000)).find()) continue;
                            out.add(w);
                        }
                        return out;
                    }

                    public McpTools.WsItem webSocketItem(int index) {
                        List<burp.api.montoya.proxy.ProxyWebSocketMessage> all = wsHist();
                        return index < 0 || index >= all.size() ? null : describeWs(all.get(index), index, true);
                    }

                    public McpTools.HistoryItem historyItem(int index) {
                        List<burp.api.montoya.proxy.ProxyHttpRequestResponse> all = hist();
                        return index < 0 || index >= all.size() ? null : describe(all.get(index), index, true);
                    }
                }, new McpServer.Prefs() {
                    public String get(String key) {
                        return api.persistence().preferences().getString(key);
                    }

                    public void set(String key, String value) {
                        api.persistence().preferences().setString(key, value);
                    }
                }, new McpServer.Prefs() { // the Proxy-history domain lists belong to the current Burp project
                    public String get(String key) {
                        return api.persistence().extensionData().getString(key);
                    }

                    public void set(String key, String value) {
                        api.persistence().extensionData().setString(key, value);
                    }
                }, msg -> api.logging().logToOutput(msg));
                panel.setMcp(mcp);
                if (!unloaded) mcp.startIfWanted();
            } catch (Throwable t) {
                api.logging().logToError("BurpShot: the MCP server could not be set up: " + t);
            }
        });

        api.userInterface().registerContextMenuItemsProvider(new ContextMenuItemsProvider() {
            @Override
            public List<Component> provideMenuItems(ContextMenuEvent event) {
                List<HttpRequestResponse> items = new ArrayList<>();
                event.messageEditorRequestResponse().ifPresent(m -> items.add(m.requestResponse()));
                if (items.isEmpty()) items.addAll(event.selectedRequestResponses());
                if (items.isEmpty()) return new ArrayList<>();
                JMenuItem mi = new JMenuItem("Send to BurpShot");
                mi.addActionListener(e -> SwingUtilities.invokeLater(() -> {
                    for (HttpRequestResponse rr : items) send(rr);
                }));
                List<Component> out = new ArrayList<>();
                out.add(mi);
                return out;
            }
        });

        // right-click in the WebSocket history or a WebSocket message editor
        try {
            api.userInterface().registerContextMenuItemsProvider(new ContextMenuItemsProvider() {
                @Override
                public List<Component> provideMenuItems(burp.api.montoya.ui.contextmenu.WebSocketContextMenuEvent event) {
                    List<WebSocketText.Frame> frames = new ArrayList<>();
                    String[] url = {""};
                    for (burp.api.montoya.ui.contextmenu.WebSocketMessage m : event.selectedWebSocketMessages()) {
                        if (frames.size() >= WebSocketText.MAX_FRAMES) break;
                        if (frames.isEmpty()) url[0] = urlOf(m);
                        frames.add(frameOf(m, null));
                    }
                    if (frames.isEmpty()) {
                        event.messageEditorWebSocket().ifPresent(e -> {
                            url[0] = urlOf(e.webSocketMessage());
                            frames.add(frameOf(e.webSocketMessage(), e.getContents()));
                        });
                    }
                    if (frames.isEmpty()) return new ArrayList<>();
                    JMenuItem mi = new JMenuItem("Send to BurpShot");
                    mi.addActionListener(e -> SwingUtilities.invokeLater(() -> {
                        try {
                            if (panel != null) panel.addWebSocket(url[0], WebSocketText.format(frames, true));
                        } catch (Throwable t) {
                            api.logging().logToError("BurpShot: " + t);
                        }
                    }));
                    List<Component> out = new ArrayList<>();
                    out.add(mi);
                    return out;
                }
            });
        } catch (Throwable t) { // an older Burp without WebSocket context menus
            api.logging().logToError("BurpShot: no WebSocket menu entry: " + t);
        }

        // keyboard shortcut: works wherever Burp offers hotkeys (message editors, Proxy history, Intruder results, Organizer, site map)
        HotKeyHandler hotKeyHandler = event -> {
            List<HttpRequestResponse> items = new ArrayList<>();
            event.messageEditorRequestResponse().ifPresent(m -> items.add(m.requestResponse()));
            if (items.isEmpty()) items.addAll(event.selectedRequestResponses());
            if (items.isEmpty()) return;
            SwingUtilities.invokeLater(() -> {
                for (HttpRequestResponse rr : items) send(rr);
            });
        };
        int registered = 0;
        for (HotKeyContext ctx : HotKeyContext.values()) {
            try {
                api.userInterface().registerHotKeyHandler(ctx, HotKey.hotKey(HOTKEY_NAME, HOTKEY), hotKeyHandler);
                registered++;
            } catch (Throwable t) {
                api.logging().logToError("BurpShot: could not register the " + HOTKEY + " shortcut in " + ctx + ": " + t);
            }
        }

        try {
            Ui.suite = api.userInterface().swingUtils().suiteFrame();
        } catch (Throwable t) {
            Ui.suite = null; // dialogs then fall back to the window that holds the BurpShot tab
        }
        RemoteHttp.burp = new BurpHttp(api); // Share's HTTP(S) uploads honour Burp's proxy / TLS settings
        api.extension().registerUnloadingHandler(() -> {
            unloaded = true;
            RemoteHttp.burp = null;
            dropHist();
            if (histDrop != null) histDrop.stop();
            McpServer m = mcp;
            if (m != null) m.stop();
            ShareDialog.cancelAll();
            if (panel != null) panel.shutdown(); // bounded: never holds Burp up when it closes
            else store.shutdown();
        });
        api.logging().logToOutput("BurpShot loaded. Right-click a request -> Extensions -> BurpShot, or press " + HOTKEY
                + " (" + registered + " hotkey contexts registered; change it in Settings -> User interface -> Hotkeys).");
    }

    private static String urlOf(burp.api.montoya.ui.contextmenu.WebSocketMessage m) {
        try {
            return m.upgradeRequest().url();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** One WebSocket message as a transcript frame; {@code contents} = what a message editor currently holds (null = the message's own payload). */
    private static WebSocketText.Frame frameOf(burp.api.montoya.ui.contextmenu.WebSocketMessage m, ByteArray contents) {
        WebSocketText.Frame f = new WebSocketText.Frame();
        f.toServer = m.direction() == burp.api.montoya.websocket.Direction.CLIENT_TO_SERVER;
        ByteArray p = contents != null ? contents : m.payload();
        if (m instanceof burp.api.montoya.proxy.ProxyWebSocketMessage) {
            burp.api.montoya.proxy.ProxyWebSocketMessage pm = (burp.api.montoya.proxy.ProxyWebSocketMessage) m;
            f.time = WebSocketText.clock(pm.time());
            ByteArray ed = pm.editedPayload();
            if (contents == null && ed != null && ed.length() > 0) {
                p = ed;
                f.edited = true;
            }
        }
        f.payload = p == null ? new byte[0] : p.getBytes();
        return f;
    }

    /** A Proxy WebSocket history message as plain data for the MCP tools; the payload is only loaded when {@code full}. */
    private McpTools.WsItem describeWs(burp.api.montoya.proxy.ProxyWebSocketMessage m, int index, boolean full) {
        McpTools.WsItem w = new McpTools.WsItem();
        w.index = index;
        w.url = urlOf(m);
        WebSocketText.Frame f = frameOf(m, null);
        w.toServer = f.toServer;
        w.time = f.time;
        w.edited = f.edited;
        w.length = f.payload.length;
        String t = WebSocketText.decode(f.payload);
        w.preview = t == null ? "[binary]" : t.length() > 80 ? t.substring(0, 80) + "..." : t;
        if (full) w.payload = f.payload;
        return w;
    }

    /** A Proxy history item as plain data for the MCP tools; the message texts are only built when {@code full}. */
    private McpTools.HistoryItem describe(burp.api.montoya.proxy.ProxyHttpRequestResponse p, int index, boolean full) {
        McpTools.HistoryItem h = new McpTools.HistoryItem();
        h.index = index;
        HttpRequest req = p.request();
        h.method = req.method();
        h.url = req.url();
        if (p.hasResponse()) {
            HttpResponse resp = p.response();
            h.status = String.valueOf(resp.statusCode());
            try {
                h.mime = String.valueOf(resp.statedMimeType());
            } catch (Throwable ignored) {
            }
        }
        if (full) {
            h.request = clean(new String(req.toByteArray().getBytes(), StandardCharsets.UTF_8));
            if (p.hasResponse()) h.response = renderResponse(p.response());
        }
        return h;
    }

    private void send(HttpRequestResponse rr) {
        try {
            HttpRequest req = rr.request();
            String request = clean(new String(req.toByteArray().getBytes(), StandardCharsets.UTF_8));
            String response = null;
            if (rr.hasResponse()) response = renderResponse(rr.response());
            if (panel != null) panel.addCapture(req.method() + " " + req.path(), request, response);
        } catch (Throwable t) {
            api.logging().logToError("BurpShot: " + t);
        }
    }

    /** Response head as-is, body decompressed when Content-Encoding says so. */
    private String renderResponse(HttpResponse resp) {
        byte[] all = resp.toByteArray().getBytes();
        int off = Math.min(Math.max(resp.bodyOffset(), 0), all.length);
        String head = new String(all, 0, off, StandardCharsets.UTF_8);
        byte[] body = java.util.Arrays.copyOfRange(all, off, all.length);
        try {
            String enc = resp.headerValue("Content-Encoding");
            if (enc != null && body.length > 0) {
                CompressionType ct = null;
                String e = enc.trim().toLowerCase();
                if (e.contains("gzip")) ct = CompressionType.GZIP;
                else if (e.contains("deflate")) ct = CompressionType.DEFLATE;
                else if (e.contains("br")) ct = CompressionType.BROTLI;
                if (ct != null) {
                    ByteArray dec = api.utilities().compressionUtils().decompress(ByteArray.byteArray(body), ct);
                    body = dec.getBytes();
                }
            }
        } catch (Throwable ignored) {
            // leave body as is
        }
        return clean(head + new String(body, StandardCharsets.UTF_8));
    }

    /** Replaces control characters / binary junk so the text stays drawable, and caps the size. */
    private static String clean(String s) {
        if (s.length() > MAX_CHARS) s = s.substring(0, MAX_CHARS);
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t') || c == 0x7f || c == 0xFFFD) sb.append('.');
            else sb.append(c);
        }
        return sb.toString();
    }
}
