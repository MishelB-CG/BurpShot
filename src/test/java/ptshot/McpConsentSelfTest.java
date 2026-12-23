package ptshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;

/** The Proxy history is handed to an MCP agent per domain, and only after the user said yes for that domain (no socket needed). */
public class McpConsentSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    static McpTools.HistoryItem item(int i, String url) {
        McpTools.HistoryItem h = new McpTools.HistoryItem();
        h.index = i;
        h.method = "GET";
        h.url = url;
        h.request = "GET / HTTP/1.1\r\nCookie: SECRET\r\n\r\n";
        h.response = "HTTP/1.1 200 OK\r\n\r\nbody";
        return h;
    }

    @SuppressWarnings("unchecked")
    static List<Object> items(Object r) {
        return (List<Object>) ((Map<String, Object>) r).get("items");
    }

    static boolean refusedHost(McpTools.Tool t, McpJson.Args a) {
        try {
            t.handler.call(a);
            return false;
        } catch (IllegalStateException e) {
            return e.getMessage().contains("Proxy history");
        } catch (Exception e) {
            return false;
        }
    }

    public static void main(String[] args) throws Exception {
        Vault.defaultIterations = Vault.ITER_MIN;

        // ---- the rules themselves
        check("host rule matches that host only", McpHistoryAccess.matches("example.com", "example.com", 443) && !McpHistoryAccess.matches("example.com", "evil-example.com", 443)
                && !McpHistoryAccess.matches("example.com", "a.example.com", 443));
        check("wildcard rule matches subdomains, not the bare domain", McpHistoryAccess.matches("*.example.com", "a.b.example.com", 443)
                && !McpHistoryAccess.matches("*.example.com", "example.com", 443) && !McpHistoryAccess.matches("*.example.com", "badexample.com", 443));
        check("port rule", McpHistoryAccess.matches("host:8443", "host", 8443) && !McpHistoryAccess.matches("host:8443", "host", 443));
        check("a pasted URL becomes a rule", "example.com:8443".equals(McpHistoryAccess.normalize(" HTTPS://User@Example.com:8443/path?x=1 ")));
        check("junk is not a rule", McpHistoryAccess.normalize("*") == null && McpHistoryAccess.normalize("a b") != null /* cut at the space */
                && McpHistoryAccess.normalize("a..b") == null && McpHistoryAccess.normalize("exa*mple.com") == null && McpHistoryAccess.normalize("h:99999") == null
                && McpHistoryAccess.normalize("$(rm -rf).com") == null && McpHistoryAccess.normalize("") == null);
        check("a list is split, normalised and de-duplicated", McpHistoryAccess.parse("A.com\nb.com, a.com;;\n*.c.com\n???").toString().equals("[a.com, b.com, *.c.com]"));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < McpHistoryAccess.MAX_RULES + 50; i++) many.append("h").append(i).append(".com\n");
        check("the list is capped", McpHistoryAccess.parse(many.toString()).size() == McpHistoryAccess.MAX_RULES);
        check("URL host and port", "api.example.com".equals(McpHistoryAccess.hostOf("https://API.example.com/x")) && McpHistoryAccess.portOf("https://a.com/") == 443
                && McpHistoryAccess.portOf("http://a.com/") == 80 && McpHistoryAccess.portOf("http://a.com:8080/") == 8080 && McpHistoryAccess.hostOf("not a url").isEmpty());
        check("a URL URI refuses still gives a host", "h.com".equals(McpHistoryAccess.hostOf("https://h.com/a b|c")));

        // ---- project storage
        Map<String, String> project = new HashMap<>();
        McpServer.Prefs pp = new McpServer.Prefs() {
            public String get(String k) {
                return project.get(k);
            }

            public void set(String k, String v) {
                project.put(k, v);
            }
        };
        project.put(McpHistoryAccess.KEY_ALLOW, "ok.example\n<script>\n*.ok2.example");
        project.put(McpHistoryAccess.KEY_BLOCK, "ok.example");
        McpHistoryAccess acc = new McpHistoryAccess(pp);
        check("lists are loaded from the project and sanitised", acc.allowed().toString().equals("[ok.example, *.ok2.example]"));
        check("blocked wins over allowed", acc.verdict("ok.example", 443) == McpHistoryAccess.Verdict.DENY);
        check("allowed by wildcard", acc.verdict("x.ok2.example", 443) == McpHistoryAccess.Verdict.ALLOW);
        check("an unknown host asks", acc.verdict("new.example", 443) == McpHistoryAccess.Verdict.ASK);
        acc.record("new.example", McpHistoryAccess.Answer.ALLOW_ALWAYS);
        check("always-allow is saved in the project", project.get(McpHistoryAccess.KEY_ALLOW).contains("new.example") && acc.verdict("new.example", 1) == McpHistoryAccess.Verdict.ALLOW);
        acc.record("s.example", McpHistoryAccess.Answer.ALLOW_SESSION);
        check("session answers are not saved", acc.verdict("s.example", 443) == McpHistoryAccess.Verdict.ALLOW && !project.get(McpHistoryAccess.KEY_ALLOW).contains("s.example"));
        acc.forgetSession();
        check("forgetting the session asks again, saved lists stay", acc.verdict("s.example", 443) == McpHistoryAccess.Verdict.ASK && acc.verdict("new.example", 443) == McpHistoryAccess.Verdict.ALLOW);
        check("an item without a host is never allowed", acc.verdict("", 443) == McpHistoryAccess.Verdict.DENY);

        // ---- the MCP tools
        Settings st = new Settings();
        Persist persist = new Persist(new CoreSelfTest.FakeEnv("CONSENT"));
        final MainPanel[] panel = new MainPanel[1];
        SwingUtilities.invokeAndWait(() -> panel[0] = new MainPanel(st, s -> { }, c -> { }, persist));
        AtomicInteger sizeCalls = new AtomicInteger();
        List<McpTools.HistoryItem> all = new ArrayList<>();
        all.add(item(0, "https://a.example/one"));
        all.add(item(1, "https://b.example/two?token=SECRET"));
        all.add(item(2, "https://a.example/three"));
        McpTools.Host host = new McpTools.Host() {
            public int historySize() {
                sizeCalls.incrementAndGet();
                return all.size();
            }

            public List<McpTools.HistoryItem> history(int from, int count, String urlRegex) {
                return new ArrayList<>(all.subList(Math.max(0, from), Math.min(all.size(), from + count)));
            }

            public McpTools.HistoryItem historyItem(int index) {
                return index < 0 || index >= all.size() ? null : all.get(index);
            }
        };
        Map<String, String> prefs = new HashMap<>();
        Map<String, String> proj = new HashMap<>();
        McpServer.Prefs pr = new McpServer.Prefs() {
            public String get(String k) {
                return prefs.get(k);
            }

            public void set(String k, String v) {
                prefs.put(k, v);
            }
        };
        McpServer.Prefs pj = new McpServer.Prefs() {
            public String get(String k) {
                return proj.get(k);
            }

            public void set(String k, String v) {
                proj.put(k, v);
            }
        };
        McpServer srv = new McpServer(panel[0], host, pr, pj, m -> { });
        McpTools.Tool list = srv.toolsForTests().find("list_burp_history");
        McpTools.Tool load = srv.toolsForTests().find("add_capture_from_burp_history");
        check("the history tools exist", list != null && load != null);
        McpJson.Args none = new McpJson.Args(new HashMap<String, Object>());
        Map<String, Object> idx = new HashMap<>();
        idx.put("index", 1.0);
        McpJson.Args one = new McpJson.Args(idx);

        List<String> asked = new ArrayList<>();
        srv.consent = (h, p, n) -> {
            asked.add(h);
            return McpHistoryAccess.Answer.DENY_SESSION;
        };
        Object r = list.handler.call(none);
        check("everything denied: no item is listed, the hidden count says so", items(r).isEmpty() && ((Map<?, ?>) r).get("hidden_items").equals(3));
        check("asked once per domain, not once per item", asked.size() == 2 && asked.contains("a.example") && asked.contains("b.example"));
        check("the note and the count do not name the hosts", !String.valueOf(r).contains("SECRET") && !String.valueOf(((Map<?, ?>) r).get("note")).contains("a.example"));
        check("a denied domain refuses a load too, without asking again", refusedHost(load, one) && asked.size() == 2);

        srv.resetHistoryPermission();
        asked.clear();
        srv.consent = (h, p, n) -> {
            asked.add(h);
            return h.equals("a.example") ? McpHistoryAccess.Answer.ALLOW_ALWAYS : McpHistoryAccess.Answer.DENY_SESSION;
        };
        r = list.handler.call(none);
        check("only the allowed domain's items are listed", items(r).size() == 2 && String.valueOf(r).contains("a.example") && !String.valueOf(r).contains("b.example"));
        check("the allowed domain is saved in the project", proj.get(McpHistoryAccess.KEY_ALLOW).equals("a.example") && !prefs.toString().contains("a.example"));
        asked.clear();
        list.handler.call(none);
        check("allowed and denied answers are remembered", asked.isEmpty());
        check("a denied domain's item cannot be loaded", refusedHost(load, one));
        idx.put("index", 0.0);
        boolean reached = false;
        try {
            load.handler.call(new McpJson.Args(idx));
            reached = true;
        } catch (IllegalStateException e) {
            reached = false;
        }
        check("an allowed domain's item loads", reached);

        McpServer next = new McpServer(panel[0], host, pr, pj, m -> { }); // a new session
        List<String> asked2 = new ArrayList<>();
        next.consent = (h, p, n) -> {
            asked2.add(h);
            return McpHistoryAccess.Answer.DENY_SESSION;
        };
        r = next.toolsForTests().find("list_burp_history").handler.call(none);
        check("the project's always-allow list survives a new session; other domains ask again", items(r).size() == 2 && asked2.size() == 1 && asked2.get(0).equals("b.example"));

        next.access().setLists("", "a.example");
        r = next.toolsForTests().find("list_burp_history").handler.call(none);
        check("a domain edited into the blocked list is hidden at once", items(r).isEmpty());

        McpServer noBurp = new McpServer(panel[0], null, pr, pj, m -> { });
        check("without Burp there are no history tools", noBurp.toolsForTests().find("list_burp_history") == null);

        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
