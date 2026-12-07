package ptshot;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small helpers for the MCP tools: tool-argument access with validation, JSON-schema builders, colour parsing. */
final class McpJson {
    private McpJson() {}

    // ------------------------------------------------------------------ JSON schema builders

    static Map<String, Object> prop(String type, String desc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        if (desc != null) m.put("description", desc);
        return m;
    }

    static Map<String, Object> str(String d) {
        return prop("string", d);
    }

    static Map<String, Object> integer(String d) {
        return prop("integer", d);
    }

    static Map<String, Object> num(String d) {
        return prop("number", d);
    }

    static Map<String, Object> bool(String d) {
        return prop("boolean", d);
    }

    static Map<String, Object> color(String d) {
        return prop("string", (d == null ? "" : d + " ") + "Colour as #RRGGBB.");
    }

    static Map<String, Object> enumOf(String d, String... values) {
        Map<String, Object> m = prop("string", d);
        List<Object> l = new ArrayList<>();
        for (String v : values) l.add(v);
        m.put("enum", l);
        return m;
    }

    static Map<String, Object> arr(Map<String, Object> items, String d) {
        Map<String, Object> m = prop("array", d);
        m.put("items", items);
        return m;
    }

    static Map<String, Object> obj(String d, Object... kv) {
        Map<String, Object> m = prop("object", d);
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) props.put((String) kv[i], kv[i + 1]);
        m.put("properties", props);
        return m;
    }

    /** An input schema: {@code required} names are listed as required. */
    static Map<String, Object> schema(String[] required, Object... kv) {
        Map<String, Object> m = obj(null, kv);
        m.remove("description");
        if (required != null && required.length > 0) {
            List<Object> r = new ArrayList<>();
            for (String s : required) r.add(s);
            m.put("required", r);
        }
        m.put("additionalProperties", Boolean.FALSE);
        return m;
    }

    static final String[] NONE = new String[0];

    // ------------------------------------------------------------------ colours

    static Color parseColor(String s) {
        if (s == null) throw new IllegalArgumentException("a colour is missing");
        String t = s.trim();
        if (t.startsWith("#")) t = t.substring(1);
        try {
            if (t.length() == 3) t = "" + t.charAt(0) + t.charAt(0) + t.charAt(1) + t.charAt(1) + t.charAt(2) + t.charAt(2);
            if (t.length() != 6) throw new NumberFormatException();
            return new Color(Integer.parseInt(t, 16));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a colour (use #RRGGBB): " + s);
        }
    }

    static String hex(Color c) {
        return c == null ? null : String.format("#%06x", c.getRGB() & 0xffffff);
    }

    // ------------------------------------------------------------------ tool arguments

    /** Read-only view of a tool's arguments; every getter validates and clamps, and reports problems as IllegalArgumentException. */
    static final class Args {
        final Map<String, Object> m;

        Args(Map<String, Object> m) {
            this.m = m == null ? new LinkedHashMap<>() : m;
        }

        boolean has(String k) {
            return m.containsKey(k);
        }

        boolean isNull(String k) {
            return m.containsKey(k) && m.get(k) == null;
        }

        /** Present and not null. */
        boolean given(String k) {
            return m.get(k) != null;
        }

        String str(String k) {
            Object o = m.get(k);
            if (!(o instanceof String)) throw new IllegalArgumentException("'" + k + "' (text) is required");
            return (String) o;
        }

        String str(String k, String d) {
            Object o = m.get(k);
            if (o == null) return d;
            if (!(o instanceof String)) throw new IllegalArgumentException("'" + k + "' must be text");
            return (String) o;
        }

        boolean bool(String k, boolean d) {
            Object o = m.get(k);
            if (o == null) return d;
            if (!(o instanceof Boolean)) throw new IllegalArgumentException("'" + k + "' must be true or false");
            return (Boolean) o;
        }

        double dbl(String k, double lo, double hi, double d) {
            Object o = m.get(k);
            if (o == null) return d;
            if (!(o instanceof Number)) throw new IllegalArgumentException("'" + k + "' must be a number");
            double v = ((Number) o).doubleValue();
            if (Double.isNaN(v) || Double.isInfinite(v)) throw new IllegalArgumentException("'" + k + "' is not a finite number");
            return Math.max(lo, Math.min(hi, v));
        }

        int integer(String k, int lo, int hi, int d) {
            return (int) Math.round(dbl(k, lo, hi, d));
        }

        int integer(String k) {
            if (!(m.get(k) instanceof Number)) throw new IllegalArgumentException("'" + k + "' (a number) is required");
            return integer(k, Integer.MIN_VALUE / 2, Integer.MAX_VALUE / 2, 0);
        }

        Color color(String k, Color d) {
            Object o = m.get(k);
            if (o == null) return d;
            if (!(o instanceof String)) throw new IllegalArgumentException("'" + k + "' must be a colour like #RRGGBB");
            return parseColor((String) o);
        }

        @SuppressWarnings("unchecked")
        List<Object> list(String k) {
            Object o = m.get(k);
            if (o == null) return null;
            if (!(o instanceof List)) throw new IllegalArgumentException("'" + k + "' must be a list");
            return (List<Object>) o;
        }

        @SuppressWarnings("unchecked")
        Args obj(String k) {
            Object o = m.get(k);
            if (o == null) return null;
            if (!(o instanceof Map)) throw new IllegalArgumentException("'" + k + "' must be an object");
            return new Args((Map<String, Object>) o);
        }

        /** One of the allowed words (case-insensitive), upper-cased; null if absent. */
        String word(String k, String... allowed) {
            Object o = m.get(k);
            if (o == null) return null;
            if (!(o instanceof String)) throw new IllegalArgumentException("'" + k + "' must be text");
            String v = ((String) o).trim();
            for (String a : allowed) if (a.equalsIgnoreCase(v)) return a;
            throw new IllegalArgumentException("'" + k + "' must be one of " + String.join(", ", allowed));
        }
    }

    // ------------------------------------------------------------------ results

    /** A tool result: text plus optional PNG images. */
    static final class Result {
        final Object value;           // String, Map or List (serialised as JSON text)
        final List<byte[]> images = new ArrayList<>();

        Result(Object value) {
            this.value = value;
        }

        Result image(byte[] png) {
            images.add(png);
            return this;
        }
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Integral doubles become longs so JSON ids and counts are written without ".0". */
    static Object tidy(Object o) {
        if (o instanceof Double) {
            double d = (Double) o;
            if (d == Math.rint(d) && Math.abs(d) < 9e15) return (long) d;
            return o;
        }
        if (o instanceof Map) {
            Map<String, Object> r = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) r.put((String) e.getKey(), tidy(e.getValue()));
            return r;
        }
        if (o instanceof List) {
            List<Object> r = new ArrayList<>();
            for (Object x : (List<?>) o) r.add(tidy(x));
            return r;
        }
        return o;
    }
}
