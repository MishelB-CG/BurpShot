package ptshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Which hosts of the Proxy history an AI agent may read, decided per domain. Two lists are kept in the current Burp project
 * (always allowed, always blocked; blocked wins) and, on top of them, the answers given during this session.
 * A host that is on neither list and has no answer yet is "ask": the user is asked the first time an agent wants it.
 *
 * Rules: {@code example.com} (that host), {@code *.example.com} (every subdomain, not the domain itself) and an optional
 * {@code :port} on either. Everything is lower case. Values read back from the project are parsed with the same limits as typed
 * ones, so an edited project cannot make this do anything but allow or block hosts.
 */
final class McpHistoryAccess {
    enum Verdict { ALLOW, DENY, ASK }

    enum Answer { ALLOW_SESSION, ALLOW_ALWAYS, DENY_SESSION, DENY_ALWAYS }

    static final String KEY_ALLOW = "ptshot.mcp.hist.allow", KEY_BLOCK = "ptshot.mcp.hist.block";
    static final int MAX_RULES = 500, MAX_RULE_CHARS = 260;

    private final McpServer.Prefs project;
    private final Set<String> sessionAllow = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> sessionDeny = Collections.synchronizedSet(new HashSet<>());
    private volatile List<String> allowed = new ArrayList<>(), blocked = new ArrayList<>();

    McpHistoryAccess(McpServer.Prefs project) {
        this.project = project;
        try {
            allowed = parse(project == null ? null : project.get(KEY_ALLOW));
            blocked = parse(project == null ? null : project.get(KEY_BLOCK));
        } catch (RuntimeException ignored) { // no project store: the lists stay empty
        }
    }

    List<String> allowed() {
        return allowed;
    }

    List<String> blocked() {
        return blocked;
    }

    /** Replaces both lists (one rule per line; anything that is not a valid rule is dropped) and saves them in the project. */
    void setLists(String allowText, String blockText) {
        allowed = parse(allowText);
        blocked = parse(blockText);
        save();
    }

    private void save() {
        if (project == null) return;
        try {
            project.set(KEY_ALLOW, String.join("\n", allowed));
            project.set(KEY_BLOCK, String.join("\n", blocked));
        } catch (RuntimeException ignored) {
        }
    }

    Verdict verdict(String host, int port) {
        if (host == null || host.isEmpty()) return Verdict.DENY;
        host = host.toLowerCase(Locale.ROOT);
        if (matchesAny(blocked, host, port) || sessionDeny.contains(host)) return Verdict.DENY;
        if (matchesAny(allowed, host, port) || sessionAllow.contains(host)) return Verdict.ALLOW;
        return Verdict.ASK;
    }

    /** Remembers the user's answer: "always" goes into the project's list, the others last until the session ends. */
    void record(String host, Answer a) {
        host = host.toLowerCase(Locale.ROOT);
        switch (a) {
            case ALLOW_SESSION:
                sessionAllow.add(host);
                break;
            case DENY_SESSION:
                sessionDeny.add(host);
                break;
            case ALLOW_ALWAYS:
                add(true, host);
                break;
            default:
                add(false, host);
                break;
        }
    }

    private void add(boolean toAllow, String host) {
        List<String> l = new ArrayList<>(toAllow ? allowed : blocked);
        if (!l.contains(host) && l.size() < MAX_RULES) l.add(host);
        if (toAllow) allowed = l;
        else blocked = l;
        save();
    }

    /** Forgets the answers of this session; the saved lists stay. */
    void forgetSession() {
        sessionAllow.clear();
        sessionDeny.clear();
    }

    int sessionAnswers() {
        return sessionAllow.size() + sessionDeny.size();
    }

    // ------------------------------------------------------------------ rules

    private static boolean matchesAny(List<String> rules, String host, int port) {
        for (String r : rules) if (matches(r, host, port)) return true;
        return false;
    }

    static boolean matches(String rule, String host, int port) {
        int colon = rule.lastIndexOf(':');
        if (colon >= 0) {
            try {
                if (Integer.parseInt(rule.substring(colon + 1)) != port) return false;
            } catch (NumberFormatException e) {
                return false;
            }
            rule = rule.substring(0, colon);
        }
        if (rule.startsWith("*.")) return host.endsWith(rule.substring(1)) && host.length() > rule.length() - 1;
        return host.equals(rule);
    }

    /** One rule from user input ("https://Example.com/path" and " *.Example.com:8443 " are both fine), or null if it is not one. */
    static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int cut = s.length();
        for (char c : new char[]{'/', '?', '#', ' ', '\t'}) {
            int i = s.indexOf(c);
            if (i >= 0 && i < cut) cut = i;
        }
        s = s.substring(0, cut);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        if (s.isEmpty() || s.length() > MAX_RULE_CHARS) return null;
        String host = s, port = "";
        int colon = s.lastIndexOf(':');
        if (colon >= 0) {
            host = s.substring(0, colon);
            port = s.substring(colon + 1);
            if (port.isEmpty() || port.length() > 5 || !port.chars().allMatch(Character::isDigit)) return null;
            int p = Integer.parseInt(port);
            if (p < 1 || p > 65535) return null;
            port = ":" + p;
        }
        String body = host.startsWith("*.") ? host.substring(2) : host;
        if (body.isEmpty() || body.startsWith(".") || body.endsWith(".") || body.contains("..") || body.contains("*")) return null;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-' || c == '.' || c == '_')) return null;
        }
        return host + port;
    }

    static List<String> parse(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text != null) {
            for (String line : text.split("[\\r\\n,;]+")) {
                String r = normalize(line);
                if (r != null && out.size() < MAX_RULES) out.add(r);
            }
        }
        return new ArrayList<>(out);
    }

    // ------------------------------------------------------------------ URLs

    /** The host of a URL in lower case, or "" if it has none. */
    static String hostOf(String url) {
        if (url == null) return "";
        try {
            String h = new java.net.URI(url.trim()).getHost();
            if (h != null) return h.toLowerCase(Locale.ROOT);
        } catch (java.net.URISyntaxException ignored) {
            // fall through to the manual parse: history URLs can hold characters URI refuses
        }
        String s = url.trim();
        int scheme = s.indexOf("://");
        if (scheme < 0) return "";
        s = s.substring(scheme + 3);
        int cut = s.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int i = s.indexOf(c);
            if (i >= 0 && i < cut) cut = i;
        }
        s = s.substring(0, cut);
        int at = s.lastIndexOf('@');
        if (at >= 0) s = s.substring(at + 1);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && s.indexOf(']') < colon) s = s.substring(0, colon);
        return s.toLowerCase(Locale.ROOT);
    }

    /** The port of a URL; 443 for https and 80 for http when it names none. */
    static int portOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url.trim());
            if (u.getPort() > 0) return u.getPort();
            return "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
        } catch (java.net.URISyntaxException | RuntimeException e) {
            return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("https") ? 443 : 80;
        }
    }
}
