package ptshot;

import java.util.ArrayList;
import java.util.List;

/** The Pretty view of JSON: containers that fit the line width stay on one line; same values, no bracket-only lines. */
public class JsonFitSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    static int lines(String s) {
        return s.split("\n", -1).length;
    }

    public static void main(String[] args) throws Exception {
        String user = "[{\"name\":\"Group Manager\",\"roleIds\":[\"62c4f649-fa5e-444d-8ad6-1a1f0980a87b\",\"0b0fb7e1-6d2f-4a35-a1d4-0d4c4a9a5c10\"],\"id\":\"180ad2a4-58eb-4d57-b5cf-1fc415a359f7\"},"
                + "{\"name\":\"System Admin\",\"roleIds\":[\"fa321a46-7a48-4161-b9a1-aa39615d4ffb\",\"401d9186-175d-4997-87fc-5a1e52556a26\"],\"id\":\"2b0c0f7a-0f1e-4c8e-9a53-3d1b2c3d4e5f\"}]";
        String burp = Json.pretty(user);
        String fit = Json.fit(user, 230);
        System.out.println(fit + "\n");
        check("values and order are unchanged (compact forms are equal)", Json.compact(fit).equals(Json.compact(burp)) && Json.compact(fit).equals(user));
        check("far fewer lines than the one-value-per-line view (" + lines(fit) + " vs " + lines(burp) + ")", lines(fit) < lines(burp) / 2);
        check("each object of the array is one line (4 lines in all)", lines(fit) == 4 && fit.startsWith("[\n  {\"name\":\"Group Manager\"") && fit.endsWith("}\n]"));
        check("a wider line keeps more on one line", lines(Json.fit(user, 400)) < lines(Json.fit(user, 60)));
        check("nothing longer than the width unless it cannot be broken", maxLine(Json.fit(user, 100)) <= 100 + 4);
        check("a tiny width falls back to one value per line", Json.fit(user, 1).equals(burp));
        check("an empty container stays {} / []", Json.fit("{\"a\":{},\"b\":[]}", 3).contains("\"a\":{}") && Json.fit("{\"a\":{},\"b\":[]}", 3).contains("\"b\":[]"));

        String tricky = "{\"s\":\"a \\\"quoted\\\" } ] , text\",\"u\":\"\\u00e9\\n\",\"n\":[1,-2.5e3,true,false,null],\"o\":{\"k\":{\"x\":[[],[1],[[2]]]}}}";
        check("escapes, brackets inside strings and nesting survive", Json.compact(Json.fit(tricky, 20)).equals(tricky) && Json.compact(Json.fit(tricky, 500)).equals(tricky));
        check("white space in the input is ignored", Json.fit(" {\n \"a\" : 1 ,\n\"b\":[ 1 , 2 ] }\n", 80).equals("{\"a\":1,\"b\":[1,2]}"));

        // text that is no longer strict JSON (edited layers): laid out the same way, every character kept
        String[] notJson = {"{\"a\":}", "{\"a\" 1}", "[1,2", "{\"a\":1} trailing", "{a:1}", "[\"unterminated]", "[1,2,]", "{\"a\":[\"x\",...],\"b\":1,...}", "[{\"a\":1},\n...\n]", "{\"a\":1}\n...", "}] stray", "{\"a\":[1,{\"b\":", "[,,]"};
        boolean keeps = true;
        for (String b : notJson) {
            for (int w : new int[]{1, 12, 120}) {
                String out = Json.fit(b, w);
                if (!out.replaceAll("\\s", "").equals(b.replaceAll("\\s", ""))) {
                    keeps = false;
                    System.out.println("   changed at width " + w + ": " + b + "  ->  " + out);
                }
            }
        }
        check("text that is not strict JSON keeps every character (trailing commas, ... markers, cut-off, text after the end)", keeps);
        check("the Pretty view does not fall back to one value per line for it", Json.prettyView("[{\"a\":1,\"b\":[1,2,]},\n...\n]").equals("[{\"a\":1,\"b\":[1,2,]},...]"));
        check("empty input stays empty", Json.fit("", 80).isEmpty() && Json.fit("  \n ", 80).isEmpty());

        // the reported case: Pretty -> Raw -> Pretty on a layer with deleted / collapsed lines must not go back to one value per line
        String edited = "[\n  {\n    \"name\":\"Group Manager\",\n    \"roleIds\":[\n      \"62c4f649-fa5e-444d-8ad6-1a1f0980a87b\",\n      ...\n    ],\n    \"id\":\"180ad2a4-58eb-4d57-b5cf-1fc415a359f7\"\n  },\n  {\n    \"name\":\"System Admin\",\n    \"roleIds\":[\n      \"fa321a46-7a48-4161-b9a1-aa39615d4ffb\",\n      ...\n    ]\n  },\n  ...\n]";
        Json.width = 230;
        String raw2 = Pretty.compact(edited, "application/json");
        String back = Pretty.format(raw2, "application/json");
        check("Raw then Pretty on an edited JSON body stays in the fit-width style (" + lines(back) + " lines, the one-value-per-line view has " + lines(edited) + ")",
                lines(back) < lines(edited) / 2 && back.contains("...") && back.replaceAll("\\s", "").equals(edited.replaceAll("\\s", "")));
        check("and Pretty, Raw, Pretty again gives the same text", Pretty.format(Pretty.compact(back, "application/json"), "application/json").equals(back));
        Json.width = 120;

        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 5000; i++) deep.append('[');
        for (int i = 0; i < 5000; i++) deep.append(']');
        String d = Json.prettyView(deep.toString());
        check("absurdly deep nesting does not overflow the stack", d != null && !d.isEmpty());
        StringBuilder big = new StringBuilder("[");
        for (int i = 0; i < 100_000; i++) big.append(i > 0 ? "," : "").append("{\"id\":").append(i).append(",\"v\":[1,2,3]}");
        big.append("]");
        long t0 = System.nanoTime();
        String out = Json.fit(big.toString(), 80);
        check("a large body is fast (" + (System.nanoTime() - t0) / 1_000_000 + " ms) and unchanged in content", (System.nanoTime() - t0) < 3_000_000_000L && Json.compact(out).equals(big.toString()));

        Json.width = 0;
        check("width 0 = Burp style, one value per line", Json.prettyView(user).equals(burp));
        Json.width = 120;

        // the message layer uses it
        Json.width = 230;
        Settings st = new Settings();
        String resp = "HTTP/2 200 OK\r\nContent-Type: application/json\r\n\r\n" + user;
        Block b = Block.http(Block.Kind.RESPONSE, resp, st);
        check("a response's Pretty view uses it (" + lines(b.text) + " lines)", lines(b.text) < lines(Json.pretty(user)) / 2 + 4 && b.text.contains("\"name\":\"Group Manager\""));
        Block raw = Block.http(Block.Kind.RESPONSE, resp, st);
        raw.pretty = false;
        raw.regenerate();
        check("the Raw view is untouched", raw.text.endsWith(user));

        // WebSocket payloads
        WebSocketText.Frame f = new WebSocketText.Frame();
        f.payload = "{\"action\":\"subscribe\",\"channels\":[\"orders\",\"prices\"]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<WebSocketText.Frame> fr = new ArrayList<>();
        fr.add(f);
        check("WebSocket JSON payloads use it too", WebSocketText.format(fr, true).contains("{\"action\":\"subscribe\",\"channels\":[\"orders\",\"prices\"]}"));

        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    static int maxLine(String s) {
        int m = 0;
        for (String l : s.split("\n")) m = Math.max(m, l.length());
        return m;
    }
}
