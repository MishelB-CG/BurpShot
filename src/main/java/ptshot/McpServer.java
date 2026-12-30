package ptshot;

import java.awt.Component;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;

import static ptshot.McpJson.map;
import static ptshot.McpJson.tidy;

/**
 * Lets an AI agent drive BurpShot over MCP (Model Context Protocol, "Streamable HTTP", JSON-RPC over POST).
 *
 * <p>Safety: off until the user switches it on; listens on 127.0.0.1:6789 only (no other interface, no fallback port); every request
 * needs the secret bearer token; requests with a foreign Host or a browser Origin are refused (DNS rebinding / cross-site calls);
 * bodies, text, images and counts are size-limited; tool calls run one at a time on the Swing thread; files are only written to / read
 * from BurpShot's screenshot folder under plain names. Credentials, encryption passwords and Share destinations are not reachable.
 */
final class McpServer {
    static final int PORT = 6789;
    static final String VERSION = "0.4.16";
    private static final String PATH = "/mcp";
    private static final int MAX_BODY = 48 << 20, MAX_TEXT_OUT = 1 << 20;
    private static final String[] PROTOCOLS = {"2025-06-18", "2025-03-26", "2024-11-05"};
    private static final String PREF_ON = "ptshot.mcp.on", PREF_TOKEN = "ptshot.mcp.token";

    /** Where the on / off state and the token are kept (Burp's extension preferences). */
    interface Prefs {
        String get(String key);

        void set(String key, String value);
    }

    private final McpTools tools;
    private final Prefs prefs;
    private final Consumer<String> log;
    private final Object lock = new Object();
    private final SecureRandom rnd = new SecureRandom();
    private ServerSocket http;   // plain sockets: Burp's bundled Java has no jdk.httpserver module
    private ExecutorService pool;
    private Thread acceptThread;
    private final java.util.Set<Socket> clients = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final MainPanel panel;
    private volatile String token;
    /** Which Proxy-history hosts an agent may read: lists kept in the Burp project plus this session's answers. */
    private final McpHistoryAccess access;

    /** Asks the user whether agents may read the Proxy history items of one host; replaced in tests (no dialogs there). */
    interface Consent {
        McpHistoryAccess.Answer ask(String host, int port, int items);
    }

    volatile Consent consent = this::askHistory;

    McpServer(MainPanel panel, McpTools.Host host, Prefs prefs, Consumer<String> log) {
        this(panel, host, prefs, prefs, log);
    }

    /** {@code project} keeps the per-domain Proxy-history lists with the current Burp project; {@code prefs} the on / off state and the token. */
    McpServer(MainPanel panel, McpTools.Host host, Prefs prefs, Prefs project, Consumer<String> log) {
        this.panel = panel;
        this.access = new McpHistoryAccess(project);
        this.tools = new McpTools(panel, host == null ? null : new Gated(host));
        this.prefs = prefs;
        this.log = log;
        String tk = null;
        try {
            tk = prefs.get(PREF_TOKEN);
        } catch (RuntimeException ignored) {
        }
        if (tk == null || tk.length() < 32) tk = newToken();
        token = tk;
    }

    /**
     * The Proxy history holds complete requests and responses (cookies, tokens, bodies). An agent only gets the items of a host the
     * user allowed, one domain at a time: the first time a host comes up the user is asked (this session / always / deny / always deny).
     */
    private final class Gated implements McpTools.Host {
        private final McpTools.Host inner;
        private int hidden;

        Gated(McpTools.Host inner) {
            this.inner = inner;
        }

        public int historySize() {
            return inner.historySize(); // a bare count: no request, URL or host
        }

        public List<McpTools.HistoryItem> history(int from, int count, String urlRegex) {
            List<McpTools.HistoryItem> out = new ArrayList<>();
            int asked = 0;
            hidden = 0;
            for (McpTools.HistoryItem h : inner.history(from, count, urlRegex)) {
                String host = McpHistoryAccess.hostOf(h.url);
                int port = McpHistoryAccess.portOf(h.url);
                McpHistoryAccess.Verdict v = access.verdict(host, port);
                if (v == McpHistoryAccess.Verdict.ASK && asked < MAX_ASKS_PER_CALL) {
                    asked++;
                    v = decide(host, port, 1);
                }
                if (v == McpHistoryAccess.Verdict.ALLOW) out.add(h);
                else hidden++;
            }
            return out;
        }

        public McpTools.HistoryItem historyItem(int index) {
            McpTools.HistoryItem h = inner.historyItem(index);
            if (h == null) return null;
            String host = McpHistoryAccess.hostOf(h.url);
            int port = McpHistoryAccess.portOf(h.url);
            McpHistoryAccess.Verdict v = access.verdict(host, port);
            if (v == McpHistoryAccess.Verdict.ASK) v = decide(host, port, 1);
            if (v != McpHistoryAccess.Verdict.ALLOW) {
                throw new IllegalStateException("The user has not allowed AI agents to read Burp's Proxy history for the host '" + (host.isEmpty() ? "(unknown)" : host)
                        + "'. They control this per domain in Burp's Settings > BurpShot > AI agent access. Do not ask again; use what the user gives you.");
            }
            return h;
        }

        public int webSocketSize() {
            return inner.webSocketSize(); // a bare count
        }

        public List<McpTools.WsItem> webSocketHistory(int from, int count, String urlRegex) {
            List<McpTools.WsItem> out = new ArrayList<>();
            int[] asked = {0};
            hidden = 0;
            for (McpTools.WsItem w : inner.webSocketHistory(from, count, urlRegex)) {
                if (verdictFor(w.url, asked) == McpHistoryAccess.Verdict.ALLOW) out.add(w);
                else hidden++;
            }
            return out;
        }

        public McpTools.WsItem webSocketItem(int index) {
            McpTools.WsItem w = inner.webSocketItem(index);
            if (w == null) return null;
            if (verdictFor(w.url, new int[]{0}) != McpHistoryAccess.Verdict.ALLOW) {
                String host = McpHistoryAccess.hostOf(w.url);
                throw new IllegalStateException("The user has not allowed AI agents to read Burp's Proxy history for the host '" + (host.isEmpty() ? "(unknown)" : host)
                        + "'. They control this per domain in Burp's Settings > BurpShot > AI agent access. Do not ask again; use what the user gives you.");
            }
            return w;
        }

        private McpHistoryAccess.Verdict verdictFor(String url, int[] asked) {
            String host = McpHistoryAccess.hostOf(url);
            int port = McpHistoryAccess.portOf(url);
            McpHistoryAccess.Verdict v = access.verdict(host, port);
            if (v == McpHistoryAccess.Verdict.ASK && asked[0] < MAX_ASKS_PER_CALL) {
                asked[0]++;
                v = decide(host, port, 1);
            }
            return v;
        }

        public int hiddenInLastListing() {
            return hidden;
        }
    }

    private static final int MAX_ASKS_PER_CALL = 5;

    /** The user's decision for one host (asks if there is none yet); a host the user does not answer for stays hidden. */
    private McpHistoryAccess.Verdict decide(String host, int port, int items) {
        if (host.isEmpty()) return McpHistoryAccess.Verdict.DENY;
        McpHistoryAccess.Answer a;
        try {
            a = consent.ask(host, port, items);
        } catch (RuntimeException e) {
            a = McpHistoryAccess.Answer.DENY_SESSION;
        }
        if (a == null) a = McpHistoryAccess.Answer.DENY_SESSION;
        access.record(host, a);
        return a == McpHistoryAccess.Answer.ALLOW_SESSION || a == McpHistoryAccess.Answer.ALLOW_ALWAYS ? McpHistoryAccess.Verdict.ALLOW : McpHistoryAccess.Verdict.DENY;
    }

    private McpHistoryAccess.Answer askHistory(String host, int port, int items) {
        Object[] opts = {"Allow for this session", "Always allow " + host, "Deny", "Always deny " + host};
        int r = javax.swing.JOptionPane.showOptionDialog(Ui.window(panel),
                "An AI agent connected over MCP wants to read Burp's Proxy history for:\n\n    " + host + (port == 80 || port == 443 ? "" : ":" + port)
                        + "\n\nThat gives it the complete requests and responses it asks for from this host - including headers, cookies, tokens and bodies - "
                        + "and it may pass them on to its AI service.\n\n"
                        + "\"Always\" is saved with this Burp project; you can edit the lists in Burp's Settings > BurpShot > AI agent access.",
                "BurpShot - AI agent access to the Proxy history", javax.swing.JOptionPane.DEFAULT_OPTION,
                javax.swing.JOptionPane.WARNING_MESSAGE, null, opts, opts[2]);
        return r == 0 ? McpHistoryAccess.Answer.ALLOW_SESSION : r == 1 ? McpHistoryAccess.Answer.ALLOW_ALWAYS
                : r == 3 ? McpHistoryAccess.Answer.DENY_ALWAYS : McpHistoryAccess.Answer.DENY_SESSION;
    }

    /** The tool registry, for tests that call tools without a socket. */
    McpTools toolsForTests() {
        return tools;
    }

    /** The per-domain lists and answers, for tests and the settings panel. */
    McpHistoryAccess access() {
        return access;
    }

    /** "Ask me again": forgets this session's answers (the lists saved in the project stay). */
    void resetHistoryPermission() {
        access.forgetSession();
    }

    private String historyState() {
        return "per domain - " + access.allowed().size() + " allowed and " + access.blocked().size() + " blocked in this Burp project, "
                + access.sessionAnswers() + " answered this session; a new domain asks you first";
    }

    private String newToken() {
        byte[] b = new byte[32];
        rnd.nextBytes(b);
        String t = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        try {
            prefs.set(PREF_TOKEN, t);
        } catch (RuntimeException ignored) {
        }
        return t;
    }

    boolean isRunning() {
        return http != null;
    }

    /** Switch from the UI (remembers the choice). Returns an error message, or null. */
    String setEnabled(boolean on) {
        try {
            prefs.set(PREF_ON, on ? "true" : "false");
        } catch (RuntimeException ignored) {
        }
        if (!on) {
            stop();
            return null;
        }
        return start();
    }

    /** At extension start: starts the server if the user left it switched on. */
    void startIfWanted() {
        String v = null;
        try {
            v = prefs.get(PREF_ON);
        } catch (RuntimeException ignored) {
        }
        if ("true".equals(v)) {
            String err = start();
            if (err != null) log.accept("BurpShot MCP: " + err);
        }
    }

    synchronized String start() {
        if (http != null) return null;
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(false);
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 16);
            pool = Executors.newFixedThreadPool(6, r -> {
                Thread t = new Thread(r, "BurpShot-MCP");
                t.setDaemon(true);
                return t;
            });
            http = ss;
            final ExecutorService p = pool;
            Thread acceptor = new Thread(() -> {
                while (!ss.isClosed()) {
                    try {
                        Socket c = ss.accept();
                        clients.add(c);
                        p.execute(() -> {
                            try {
                                serve(c);
                            } finally {
                                clients.remove(c);
                            }
                        });
                    } catch (IOException e) {
                        if (ss.isClosed()) break;
                    } catch (RuntimeException e) { // pool shut down
                        break;
                    }
                }
            }, "BurpShot-MCP-accept");
            acceptor.setDaemon(true);
            acceptThread = acceptor;
            acceptor.start();
            log.accept("BurpShot MCP server listening on http://127.0.0.1:" + PORT + PATH + " (this computer only; bearer token required).");
            return null;
        } catch (BindException e) {
            return "Port " + PORT + " on 127.0.0.1 is not available (another program is using it), so the BurpShot MCP server was not started.";
        } catch (Throwable e) { // also linkage errors: never let a problem here reach Burp
            return "The BurpShot MCP server could not start: " + e;
        }
    }

    synchronized void stop() {
        if (http == null) return;
        try {
            http.close();
        } catch (IOException | RuntimeException ignored) {
        }
        http = null;
        access.forgetSession(); // a new session with an agent asks again
        for (Socket c : clients) { // end connections that are waiting for a client, so no worker stays blocked in a read
            try {
                c.close();
            } catch (IOException | RuntimeException ignored) {
            }
        }
        clients.clear();
        ExecutorService p = pool;
        pool = null;
        if (p != null) {
            p.shutdownNow();
            try {
                p.awaitTermination(2, TimeUnit.SECONDS); // bounded: Burp must never hang on unload
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread a = acceptThread;
        acceptThread = null;
        if (a != null && a != Thread.currentThread()) {
            a.interrupt();
            try {
                a.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log.accept("BurpShot MCP server stopped.");
    }

    // ------------------------------------------------------------------ HTTP (a minimal HTTP/1.1 reader / writer)

    /** One request. Header names are lower-case. */
    private static final class Req {
        String method, path;
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];
        boolean tooLarge;
    }

    private static String line(InputStream in, int max) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                int n = sb.length();
                if (n > 0 && sb.charAt(n - 1) == '\r') sb.setLength(n - 1);
                return sb.toString();
            }
            sb.append((char) c);
            if (sb.length() > max) throw new IOException("line too long");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private Req read(InputStream in) throws IOException {
        String first = line(in, 8192);
        if (first == null || first.isEmpty()) return null;
        String[] p = first.split(" ");
        if (p.length < 2) throw new IOException("bad request line");
        Req r = new Req();
        r.method = p[0];
        r.path = p[1];
        int total = 0;
        String h;
        while ((h = line(in, 8192)) != null && !h.isEmpty()) {
            if ((total += h.length()) > 32768) throw new IOException("headers too large");
            int c = h.indexOf(':');
            if (c > 0) r.headers.put(h.substring(0, c).trim().toLowerCase(java.util.Locale.ROOT), h.substring(c + 1).trim());
        }
        String te = r.headers.get("transfer-encoding");
        String cl = r.headers.get("content-length");
        if (te != null && te.toLowerCase(java.util.Locale.ROOT).contains("chunked")) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            while (true) {
                String sz = line(in, 64);
                if (sz == null) throw new IOException("bad chunk");
                int semi = sz.indexOf(';');
                int n;
                try {
                    n = Integer.parseInt((semi >= 0 ? sz.substring(0, semi) : sz).trim(), 16);
                } catch (NumberFormatException e) {
                    throw new IOException("bad chunk size");
                }
                if (n == 0) {
                    while ((h = line(in, 8192)) != null && !h.isEmpty()) { /* trailers */ }
                    break;
                }
                if (o.size() + (long) n > MAX_BODY) {
                    r.tooLarge = true;
                    return r;
                }
                readFully(in, o, n);
                line(in, 8);
            }
            r.body = o.toByteArray();
        } else if (cl != null) {
            long n;
            try {
                n = Long.parseLong(cl);
            } catch (NumberFormatException e) {
                throw new IOException("bad Content-Length");
            }
            if (n < 0) throw new IOException("bad Content-Length");
            if (n > MAX_BODY) {
                r.tooLarge = true;
                return r;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream((int) Math.min(n, 1 << 20));
            readFully(in, o, (int) n);
            r.body = o.toByteArray();
        }
        return r;
    }

    private static void readFully(InputStream in, ByteArrayOutputStream o, int n) throws IOException {
        byte[] buf = new byte[65536];
        while (n > 0) {
            int k = in.read(buf, 0, Math.min(buf.length, n));
            if (k < 0) throw new IOException("connection closed early");
            o.write(buf, 0, k);
            n -= k;
        }
    }

    private static void send(OutputStream out, int code, String reason, String type, byte[] body, String... extra) throws IOException {
        StringBuilder h = new StringBuilder("HTTP/1.1 " + code + " " + reason + "\r\n");
        if (type != null) h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Cache-Control: no-store\r\nConnection: close\r\nContent-Length: ").append(body == null ? 0 : body.length).append("\r\n");
        for (String e : extra) h.append(e).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (body != null && body.length > 0) out.write(body);
        out.flush();
    }

    private static void sendError(OutputStream out, int code, String reason, String msg, String... extra) throws IOException {
        send(out, code, reason, "application/json", Mini.write(map("error", msg)).getBytes(StandardCharsets.UTF_8), extra);
    }

    private boolean tokenOk(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] a = header.substring(7).trim().getBytes(StandardCharsets.UTF_8), b = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    /** Serves one connection (one request; the connection is closed afterwards). */
    private void serve(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(30_000);
            s.setTcpNoDelay(true);
            InputStream in = new java.io.BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            Req req;
            try {
                req = read(in);
            } catch (IOException e) {
                try {
                    sendError(out, 400, "Bad Request", "bad request");
                } catch (IOException ignored) {
                }
                return;
            }
            if (req == null) return;
            handle(req, out);
        } catch (IOException ignored) {
            // the client went away
        } catch (Throwable t) {
            log.accept("BurpShot MCP: " + t);
        }
    }

    private void handle(Req req, OutputStream out) throws IOException {
        String host = req.headers.get("host");
        if (host == null || !(host.equals("127.0.0.1:" + PORT) || host.equalsIgnoreCase("localhost:" + PORT))) {
            sendError(out, 403, "Forbidden", "bad Host header");
            return;
        }
        String origin = req.headers.get("origin");
        if (origin != null && !(origin.startsWith("http://127.0.0.1") || origin.startsWith("http://localhost"))) {
            sendError(out, 403, "Forbidden", "browser requests from other sites are not allowed");
            return;
        }
        String path = req.path.indexOf('?') >= 0 ? req.path.substring(0, req.path.indexOf('?')) : req.path;
        if (!PATH.equals(path)) {
            sendError(out, 404, "Not Found", "the MCP endpoint is " + PATH);
            return;
        }
        if (!tokenOk(req.headers.get("authorization"))) {
            sendError(out, 401, "Unauthorized", "missing or wrong access token (BurpShot > MCP info...)", "WWW-Authenticate: Bearer");
            return;
        }
        if (!"POST".equals(req.method)) {
            sendError(out, 405, "Method Not Allowed", "use POST", "Allow: POST");
            return;
        }
        if (req.tooLarge) {
            sendError(out, 413, "Payload Too Large", "request too large");
            return;
        }
        Object parsed;
        try {
            parsed = Mini.parse(new String(req.body, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            send(out, 400, "Bad Request", "application/json", Mini.write(rpcError(null, -32700, "Parse error")).getBytes(StandardCharsets.UTF_8));
            return;
        }
        Object resp;
        try {
            if (parsed instanceof List) {
                List<Object> res = new ArrayList<>();
                for (Object o : (List<?>) parsed) {
                    Object r = process(o);
                    if (r != null) res.add(r);
                }
                resp = res.isEmpty() ? null : res;
            } else {
                resp = process(parsed);
            }
        } catch (Throwable t) {
            log.accept("BurpShot MCP: " + t);
            sendError(out, 500, "Internal Server Error", "internal error");
            return;
        }
        if (resp == null) send(out, 202, "Accepted", null, null);
        else send(out, 200, "OK", "application/json", Mini.write(tidy(resp)).getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ JSON-RPC

    private static Map<String, Object> rpcError(Object id, int code, String msg) {
        return map("jsonrpc", "2.0", "id", id, "error", map("code", code, "message", msg));
    }

    @SuppressWarnings("unchecked")
    private Object process(Object o) {
        if (!(o instanceof Map)) return rpcError(null, -32600, "Invalid Request");
        Map<String, Object> req = (Map<String, Object>) o;
        Object id = req.get("id");
        boolean notification = !req.containsKey("id");
        Object m = req.get("method");
        if (!(m instanceof String)) return notification ? null : rpcError(id, -32600, "Invalid Request");
        String method = (String) m;
        Map<String, Object> params = req.get("params") instanceof Map ? (Map<String, Object>) req.get("params") : new LinkedHashMap<>();
        try {
            Object result;
            switch (method) {
                case "initialize": {
                    String want = params.get("protocolVersion") instanceof String ? (String) params.get("protocolVersion") : PROTOCOLS[0];
                    String ver = PROTOCOLS[0];
                    for (String p : PROTOCOLS) if (p.equals(want)) ver = p;
                    result = map("protocolVersion", ver, "capabilities", map("tools", map("listChanged", false)),
                            "serverInfo", map("name", "burpshot", "title", "BurpShot", "version", VERSION), "instructions", INSTRUCTIONS);
                    break;
                }
                case "ping":
                    result = new LinkedHashMap<String, Object>();
                    break;
                case "tools/list": {
                    List<Object> l = new ArrayList<>();
                    for (McpTools.Tool t : tools.tools) {
                        l.add(map("name", t.name, "description", t.description, "inputSchema", t.schema,
                                "annotations", map("readOnlyHint", t.readOnly, "destructiveHint", false, "openWorldHint", false)));
                    }
                    result = map("tools", l);
                    break;
                }
                case "tools/call":
                    result = call(params);
                    break;
                default:
                    if (notification) return null; // notifications/initialized, notifications/cancelled ...
                    return rpcError(id, -32601, "Method not found: " + method);
            }
            return notification ? null : map("jsonrpc", "2.0", "id", id, "result", result);
        } catch (IllegalArgumentException e) {
            return notification ? null : rpcError(id, -32602, e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Object call(Map<String, Object> params) {
        Object nm = params.get("name");
        McpTools.Tool tool = nm instanceof String ? tools.find((String) nm) : null;
        if (tool == null) throw new IllegalArgumentException("Unknown tool: " + nm);
        Map<String, Object> args = params.get("arguments") instanceof Map ? (Map<String, Object>) params.get("arguments") : new LinkedHashMap<>();
        McpJson.Args a = new McpJson.Args(args);
        Object value;
        try {
            synchronized (lock) { // one tool call at a time
                FutureTask<Object> f = new FutureTask<>(() -> tool.handler.call(a));
                SwingUtilities.invokeLater(f);
                value = f.get(120, TimeUnit.SECONDS);
            }
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            if (c instanceof IllegalArgumentException || c instanceof IllegalStateException) return failure(c.getMessage());
            if (c instanceof IOException) return failure("I/O problem: " + c.getMessage());
            log.accept("BurpShot MCP: tool " + tool.name + " failed: " + c);
            return failure("internal error in " + tool.name + " (" + c.getClass().getSimpleName() + ")");
        } catch (TimeoutException e) {
            return failure("BurpShot's window did not respond in time (is a dialog open?). Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure("interrupted");
        }
        List<Object> content = new ArrayList<>();
        McpJson.Result r = value instanceof McpJson.Result ? (McpJson.Result) value : null;
        Object v = r != null ? r.value : value;
        String text = v instanceof String ? (String) v : Mini.write(tidy(v));
        if (text.length() > MAX_TEXT_OUT) text = text.substring(0, MAX_TEXT_OUT) + "\n[output cut]";
        content.add(map("type", "text", "text", text));
        if (r != null) for (byte[] png : r.images) content.add(map("type", "image", "data", Base64.getEncoder().encodeToString(png), "mimeType", "image/png"));
        return map("content", content, "isError", false);
    }

    private static Object failure(String msg) {
        return map("content", java.util.Collections.singletonList(map("type", "text", "text", "Error: " + msg)), "isError", true);
    }

    private static final String INSTRUCTIONS = "BurpShot builds evidence screenshots for pentest reports. Typical flow: create_capture (or add_capture_from_burp_history), "
            + "add layers (add_http_layer, add_terminal_layer, add_text_layer, add_table_layer, add_image_layer), tidy them (set_http_filters, edit_lines, replace_text, "
            + "collapse_text), mark what matters (add_annotation with type BOX / ARROW, PIXELATE or BLUR to hide secrets), then render_capture to look at the result and "
            + "save_capture_png to write the file. Layers are addressed by 0-based index (get_capture). Every change is one undo step and visible to the user in BurpShot. "
            + "Hide real secrets (tokens, passwords, personal data) with PIXELATE annotations or replace_text before saving, and check the rendered image.";

    // ------------------------------------------------------------------ info dialog

    String url() {
        return "http://127.0.0.1:" + PORT + PATH;
    }

    String claudeCodeCommand() {
        return "claude mcp add --transport http burpshot " + url() + " --header \"Authorization: Bearer " + token + "\"";
    }

    String jsonConfig() {
        return "{\n  \"mcpServers\": {\n    \"burpshot\": {\n      \"type\": \"http\",\n      \"url\": \"" + url() + "\",\n      \"headers\": { \"Authorization\": \"Bearer " + token + "\" }\n    }\n  }\n}";
    }

    String stdioBridge() {
        return "npx -y mcp-remote " + url() + " --header \"Authorization:Bearer " + token + "\"";
    }

    /**
     * The "which domains may an agent read from the Proxy history" lists as a section of the settings page: one rule per line,
     * saved with the current Burp project. Blocked wins over allowed.
     */
    javax.swing.JComponent accessPanel() {
        javax.swing.JPanel p = new javax.swing.JPanel(new java.awt.BorderLayout(0, 4));
        p.setOpaque(false);
        javax.swing.JLabel note = new javax.swing.JLabel("<html>Which domains an AI agent (MCP) may read from Burp's Proxy history. Saved with the <b>current Burp project</b>. "
                + "One per line: <code>example.com</code>, <code>*.example.com</code> (subdomains), <code>host:8443</code>. "
                + "A domain on neither list asks you the first time an agent wants it. Blocked wins.</html>");
        p.add(note, java.awt.BorderLayout.NORTH);
        javax.swing.JTextArea allow = area(access.allowed()), block = area(access.blocked());
        javax.swing.JPanel lists = new javax.swing.JPanel(new java.awt.GridLayout(1, 2, 8, 0));
        lists.setOpaque(false);
        lists.add(titled("Always allowed", allow));
        lists.add(titled("Always blocked", block));
        p.add(lists, java.awt.BorderLayout.CENTER);
        javax.swing.JPanel south = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 6, 2));
        south.setOpaque(false);
        javax.swing.JLabel state = new javax.swing.JLabel(" ");
        Runnable apply = () -> {
            access.setLists(allow.getText(), block.getText());
            allow.setText(String.join("\n", access.allowed()));
            block.setText(String.join("\n", access.blocked()));
            state.setText("Saved: " + access.allowed().size() + " allowed, " + access.blocked().size() + " blocked");
        };
        javax.swing.JButton save = new javax.swing.JButton("Apply");
        save.addActionListener(e -> apply.run());
        javax.swing.JButton forget = new javax.swing.JButton("Forget this session's answers");
        forget.setToolTipText("Domains you answered Allow / Deny for \"this session\" are asked again. The lists above stay");
        forget.addActionListener(e -> {
            resetHistoryPermission();
            state.setText("Session answers forgotten");
        });
        java.awt.event.FocusAdapter onLeave = new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                apply.run();
            }
        };
        allow.addFocusListener(onLeave);
        block.addFocusListener(onLeave);
        south.add(save);
        south.add(forget);
        south.add(state);
        p.add(south, java.awt.BorderLayout.SOUTH);
        return p;
    }

    private static javax.swing.JTextArea area(List<String> rules) {
        javax.swing.JTextArea a = new javax.swing.JTextArea(String.join("\n", rules), 6, 20);
        a.setLineWrap(false);
        return a;
    }

    private static javax.swing.JComponent titled(String title, javax.swing.JTextArea a) {
        javax.swing.JPanel p = new javax.swing.JPanel(new java.awt.BorderLayout(0, 2));
        p.setOpaque(false);
        p.add(new javax.swing.JLabel(title), java.awt.BorderLayout.NORTH);
        p.add(Ui.fast(new javax.swing.JScrollPane(a)), java.awt.BorderLayout.CENTER);
        return p;
    }

    void showInfo(Component parent) {
        java.awt.Window w = Ui.window(parent);
        javax.swing.JDialog d = new javax.swing.JDialog(w, "BurpShot - AI agent access (MCP)", java.awt.Dialog.ModalityType.MODELESS);
        javax.swing.JTextArea ta = new javax.swing.JTextArea();
        ta.setEditable(false);
        ta.setLineWrap(true);
        ta.setWrapStyleWord(true);
        ta.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, Math.max(16, new javax.swing.JLabel().getFont().getSize() + 4)));
        Runnable fill = () -> ta.setText("Status: " + (isRunning() ? "RUNNING" : "off (tick \"AI agent access (MCP)\" to start it)") + "\n"
                + "Address: " + url() + "   (this computer only)\n"
                + "Access token: " + token + "\n"
                + "Proxy history: " + historyState() + "\n\n"
                + "Claude Code:\n" + claudeCodeCommand() + "\n\n"
                + "Other clients (JSON):\n" + jsonConfig() + "\n\n"
                + "Clients that only speak stdio:\n" + stdioBridge() + "\n\n"
                + "What an agent can do: everything the tabs do (create captures, add / edit / order layers, filters, annotations, drawing, crop, settings, render, save PNG to the screenshot folder). "
                + "Reading Burp's Proxy history (requests, responses, cookies) is decided per domain: you are asked the first time a host comes up, and the domains you always allow or block are listed in Burp's Settings > BurpShot > AI agent access (saved with the Burp project). "
                + "It cannot reach Share destinations, passwords or encryption. Every change is one undo step. Switch it off when you do not need it; the token stays on this computer only - treat it like a password.");
        fill.run();
        ta.setCaretPosition(0);
        javax.swing.JPanel buttons = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 6, 6));
        buttons.add(copyBtn("Copy token", () -> token));
        buttons.add(copyBtn("Copy Claude Code command", this::claudeCodeCommand));
        buttons.add(copyBtn("Copy JSON config", this::jsonConfig));
        javax.swing.JButton renew = new javax.swing.JButton("New token");
        renew.setToolTipText("Invalidates the old token: connected agents must be given the new one");
        renew.addActionListener(e -> {
            if (javax.swing.JOptionPane.showConfirmDialog(d, "Create a new token? Agents using the old one will be refused.", "New token", javax.swing.JOptionPane.OK_CANCEL_OPTION) == javax.swing.JOptionPane.OK_OPTION) {
                token = newToken();
                access.forgetSession();
                fill.run();
            }
        });
        buttons.add(renew);
        javax.swing.JButton reset = new javax.swing.JButton("Forget this session's answers");
        reset.setToolTipText("Forget the Allow / Deny answers of this session: you are asked again when an agent wants a host. The domains saved in the project stay");
        reset.addActionListener(e -> {
            resetHistoryPermission();
            fill.run();
        });
        buttons.add(reset);
        javax.swing.JButton close = new javax.swing.JButton("Close");
        close.addActionListener(e -> d.dispose());
        buttons.add(close);
        d.getContentPane().add(new javax.swing.JScrollPane(ta), java.awt.BorderLayout.CENTER);
        d.getContentPane().add(buttons, java.awt.BorderLayout.SOUTH);
        d.setSize(1000, 700);
        d.setLocationRelativeTo(parent);
        d.setVisible(true);
    }

    private javax.swing.JButton copyBtn(String text, java.util.function.Supplier<String> what) {
        javax.swing.JButton b = new javax.swing.JButton(text);
        b.addActionListener(e -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(what.get()), null));
        return b;
    }
}
