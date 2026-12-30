package ptshot;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;

/** WebSocket transcripts: the text, the MCP tools and the per-domain consent for Burp's WebSocket history (needs a display for the capture tabs). */
public class WebSocketSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    static WebSocketText.Frame frame(boolean toServer, String payload, String time) {
        WebSocketText.Frame f = new WebSocketText.Frame();
        f.toServer = toServer;
        f.payload = payload.getBytes(StandardCharsets.UTF_8);
        f.time = time;
        return f;
    }

    static McpTools.WsItem ws(int i, String url, boolean toServer, String payload) {
        McpTools.WsItem w = new McpTools.WsItem();
        w.index = i;
        w.url = url;
        w.toServer = toServer;
        w.payload = payload.getBytes(StandardCharsets.UTF_8);
        w.length = w.payload.length;
        w.time = "12:00:0" + i + ".000";
        w.preview = payload;
        return w;
    }

    public static void main(String[] args) throws Exception {
        Vault.defaultIterations = Vault.ITER_MIN;

        // ---- the transcript text
        List<WebSocketText.Frame> fr = new ArrayList<>();
        fr.add(frame(true, "{\"action\":\"subscribe\",\"ch\":[1,2]}", "12:03:41.120"));
        fr.add(frame(false, "hello \u05e9\u05dc\u05d5\u05dd", null));
        String t = WebSocketText.format(fr, true);
        check("each message has a Client -> Server / Server -> Client heading", t.startsWith("Client -> Server\n{") && t.contains("\n\nServer -> Client\nhello"));
        check("no address, numbering or time is shown", !t.contains("WebSocket") && !t.contains("#1") && !t.contains("12:03:41") && !t.contains("wss://"));
        check("short JSON payloads stay on one line in the Pretty view", t.contains("{\"action\":\"subscribe\",\"ch\":[1,2]}"));
        Json.width = 0;
        check("with JSON width 0 they are one value per line, like Burp", WebSocketText.format(fr, true).contains("{\n  \"action\":\"subscribe\""));
        Json.width = 120;
        check("non-English text is kept", t.contains("\u05e9\u05dc\u05d5\u05dd"));
        check("pretty can be switched off", WebSocketText.format(fr, false).contains("{\"action\":\"subscribe\",\"ch\":[1,2]}"));
        check("plain http becomes ws", WebSocketText.wsUrl("http://a/b").equals("ws://a/b") && WebSocketText.wsUrl("ws://a").equals("ws://a"));

        WebSocketText.Frame bin = new WebSocketText.Frame();
        bin.payload = new byte[]{0, 1, 2, 'A', 'B', (byte) 0xff};
        String h = WebSocketText.format(java.util.Collections.singletonList(bin), true);
        check("binary payloads become a hex dump", h.contains("[binary, 6 bytes]") && h.contains("00 01 02 41 42 ff") && h.contains("|...AB.|"));
        byte[] big = new byte[1000];
        big[0] = 1;
        check("a big binary payload is cut", WebSocketText.hex(big).contains("... 744 more byte(s)"));
        check("an empty payload is said so", WebSocketText.payloadText(new byte[0], true).equals("(empty)"));
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < WebSocketText.MAX_TEXT_CHARS + 50; i++) longText.append('x');
        check("a huge text payload is cut", WebSocketText.payloadText(longText.toString().getBytes(StandardCharsets.UTF_8), false).contains("... 50 more character(s)"));
        List<WebSocketText.Frame> many = new ArrayList<>();
        for (int i = 0; i < WebSocketText.MAX_FRAMES + 7; i++) many.add(frame(true, "m", null));
        check("too many messages are cut and counted", WebSocketText.format(many, true).contains("7 more message(s) not shown"));
        WebSocketText.Frame ed = frame(true, "x", null);
        ed.edited = true;
        check("an edited message is marked", WebSocketText.format(java.util.Collections.singletonList(ed), true).contains("(edited)"));
        check("invalid UTF-8 is binary, not garbled text", WebSocketText.decode(new byte[]{(byte) 0xc3, 0x28}) == null && "ok".equals(WebSocketText.decode("ok".getBytes(StandardCharsets.UTF_8))));

        // ---- MCP tools
        Settings st = new Settings();
        Persist persist = new Persist(new CoreSelfTest.FakeEnv("WS"));
        final MainPanel[] panel = new MainPanel[1];
        SwingUtilities.invokeAndWait(() -> panel[0] = new MainPanel(st, s -> { }, c -> { }, persist));
        List<McpTools.WsItem> all = new ArrayList<>();
        all.add(ws(0, "https://a.example/socket", true, "{\"a\":1}"));
        all.add(ws(1, "https://b.example/live", false, "SECRET-B"));
        all.add(ws(2, "https://a.example/socket", false, "pong"));
        McpTools.Host host = new McpTools.Host() {
            public int historySize() {
                return 0;
            }

            public List<McpTools.HistoryItem> history(int from, int count, String urlRegex) {
                return new ArrayList<>();
            }

            public McpTools.HistoryItem historyItem(int index) {
                return null;
            }

            public int webSocketSize() {
                return all.size();
            }

            public List<McpTools.WsItem> webSocketHistory(int from, int count, String urlRegex) {
                List<McpTools.WsItem> l = new ArrayList<>();
                for (McpTools.WsItem w : all) {
                    McpTools.WsItem c = new McpTools.WsItem();
                    c.index = w.index;
                    c.url = w.url;
                    c.toServer = w.toServer;
                    c.time = w.time;
                    c.length = w.length;
                    c.preview = w.preview; // no payload: only webSocketItem loads it
                    l.add(c);
                }
                return l;
            }

            public McpTools.WsItem webSocketItem(int index) {
                return index < 0 || index >= all.size() ? null : all.get(index);
            }
        };
        Map<String, String> prefs = new HashMap<>();
        McpServer.Prefs pr = new McpServer.Prefs() {
            public String get(String k) {
                return prefs.get(k);
            }

            public void set(String k, String v) {
                prefs.put(k, v);
            }
        };
        McpServer srv = new McpServer(panel[0], host, pr, m -> { });
        McpTools tools = srv.toolsForTests();
        McpTools.Tool create = tools.find("create_capture"), addWs = tools.find("add_websocket_layer"), list = tools.find("list_burp_websocket_history");
        check("the WebSocket tools exist", create != null && addWs != null && list != null);
        McpJson.Args none = new McpJson.Args(new HashMap<String, Object>());
        create.handler.call(none);

        Map<String, Object> m1 = new HashMap<>(), m2 = new HashMap<>();
        m1.put("direction", "client_to_server");
        m1.put("payload", "{\"q\":\"x\"}");
        m2.put("direction", "SERVER_TO_CLIENT");
        m2.put("payload", "ok");
        Map<String, Object> in = new HashMap<>();
        List<Object> msgs = new ArrayList<>();
        msgs.add(m1);
        msgs.add(m2);
        in.put("messages", msgs);
        addWs.handler.call(new McpJson.Args(in));
        CapturePanel cp = panel[0].selectedCapture();
        Block b = cp.blocks().get(cp.blocks().size() - 1);
        check("a layer is added from given messages", b.kind == Block.Kind.CUSTOM && b.text.startsWith("Client -> Server\n") && b.text.contains("\n\nServer -> Client\nok"));
        check("the layer has no label row and short JSON stays on one line", b.text.contains("Client -> Server\n{\"q\":\"x\"}") && !b.showLabel);

        Map<String, Object> bad = new HashMap<>();
        List<Object> one = new ArrayList<>();
        one.add(new HashMap<String, Object>());
        bad.put("messages", one);
        boolean rejected = false;
        try {
            addWs.handler.call(new McpJson.Args(bad));
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        check("a message without a direction is rejected", rejected);

        // ---- consent per domain also covers the WebSocket history
        List<String> asked = new ArrayList<>();
        srv.consent = (hh, p, n) -> {
            asked.add(hh);
            return hh.equals("a.example") ? McpHistoryAccess.Answer.ALLOW_SESSION : McpHistoryAccess.Answer.DENY_SESSION;
        };
        Object r = list.handler.call(none);
        String shown = String.valueOf(r);
        check("only the allowed domain's WebSocket items are listed", shown.contains("wss://a.example/socket") && !shown.contains("b.example") && !shown.contains("SECRET-B"));
        check("the hidden count is reported, once per domain asked", shown.contains("hidden_items=1") && asked.size() == 2);

        Map<String, Object> hi = new HashMap<>();
        List<Object> ix = new ArrayList<>();
        ix.add(0.0);
        ix.add(2.0);
        hi.put("history_indices", ix);
        addWs.handler.call(new McpJson.Args(hi));
        Block h2 = cp.blocks().get(cp.blocks().size() - 1);
        check("history indices of an allowed domain are added, without time or address", h2.text.startsWith("Client -> Server\n") && h2.text.contains("Server -> Client\npong") && !h2.text.contains("12:00:0"));
        Map<String, Object> hb = new HashMap<>();
        List<Object> ib = new ArrayList<>();
        ib.add(1.0);
        hb.put("history_indices", ib);
        boolean refused = false;
        try {
            addWs.handler.call(new McpJson.Args(hb));
        } catch (IllegalStateException e) {
            refused = e.getMessage().contains("Proxy history");
        }
        check("a denied domain's message cannot be added", refused);

        McpServer noBurp = new McpServer(panel[0], null, pr, m -> { });
        check("without Burp there is no WebSocket listing", noBurp.toolsForTests().find("list_burp_websocket_history") == null);

        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
