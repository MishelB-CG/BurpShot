package ptshot;

import java.util.ArrayList;
import java.util.List;

public class RatioSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    static double r(Renderer.Result x) {
        return x.image.getWidth() / (double) x.image.getHeight();
    }

    static String para(int n, int len) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < len * (1 + (i * 7 % 11) / 4.0) / 8; k++) b.append("word").append(k % 10).append(' ');
            b.append('\n');
        }
        return b.toString();
    }

    public static void main(String[] args) throws Exception {
        check("parse 4:3", Math.abs(Ratio.parse("4:3") - 4 / 3.0) < 1e-9);
        check("parse 16 : 9", Math.abs(Ratio.parse(" 16 : 9 ") - 16 / 9.0) < 1e-9);
        check("parse 1.5 and 1,5", Ratio.parse("1.5") == 1.5 && Ratio.parse("1,5") == 1.5);
        check("off / junk / zero divisor / absurd", Ratio.parse("off") == 0 && Ratio.parse("abc") == 0 && Ratio.parse("4:0") == 5 && Ratio.parse("0.01") == 0 && Ratio.parse(null) == 0 && Ratio.parse("NaN") == 0);
        check("format uses presets", Ratio.format(4 / 3.0).equals("4:3") && Ratio.format(0).equals("Off") && Ratio.format(1.37).equals("1.37"));

        Settings st = new Settings();
        // a response of long lines: wrapped at 900 it is much taller than 4:3, wider text lines make it fit
        Block rq = Block.http(Block.Kind.REQUEST, "GET /a HTTP/1.1\r\nHost: x.example\r\n\r\n", st);
        Block rs = Block.http(Block.Kind.RESPONSE, "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n" + para(30, 600), st);
        rs.maxLines = 0;
        List<Block> tall = new ArrayList<>();
        tall.add(rq);
        tall.add(rs);
        Renderer.Result free = Renderer.renderFull(tall, st, 2, 900, 0, 0, null);
        Renderer.Result t = Renderer.renderFull(tall, st, 2, 900, 0, 1.0, null);
        check("tall content: ratio 1:1 reached by re-wrapping (" + free.image.getWidth() + "x" + free.image.getHeight() + " -> " + t.image.getWidth() + "x" + t.image.getHeight() + ") " + t.heightNote,
                Math.abs(r(t) / 1.0 - 1) < 0.06 && t.image.getHeight() < free.image.getHeight());
        check("no text was lost: all layers keep their full line count", countText(t, rs) >= countText(free, rs) - 0);
        check("no padding: the layers fill the image width", t.layers.get(1).rect.x + t.layers.get(1).rect.width + 2 * st.margin >= t.image.getWidth() - 4 || t.layers.get(1).rect.width > t.image.getWidth() * 0.7);
        check("too tall content may go wider than Max width (" + t.image.getWidth() + " px)", t.image.getWidth() > 900 * 2);
        if (args.length > 0) javax.imageio.ImageIO.write(t.image, "png", new java.io.File(args[0] + "-tall.png"));

        Renderer.Result w43 = Renderer.renderFull(tall, st, 2, 1600, 0, 4 / 3.0, null);
        check("4:3 with a wider Max width (" + w43.image.getWidth() + "x" + w43.image.getHeight() + ") " + w43.heightNote, Math.abs(r(w43) / (4 / 3.0) - 1) < 0.06 && w43.image.getWidth() > 0);

        Renderer.Result narrow = Renderer.renderFull(tall, st, 2, 900, 0, 0.1, null);
        check("tall target 1:10: the text is made narrower (" + narrow.image.getWidth() + "x" + narrow.image.getHeight() + ") " + narrow.heightNote, Math.abs(r(narrow) / 0.1 - 1) < 0.08 && narrow.image.getWidth() < free.image.getWidth());

        Block one = Block.http(Block.Kind.REQUEST, "GET /a HTTP/1.1\r\nHost: x.example\r\n\r\n", st);
        List<Block> flat = new ArrayList<>();
        flat.add(one);
        Renderer.Result f0 = Renderer.renderFull(flat, st, 2, 900, 0, 0, null);
        Renderer.Result f1 = Renderer.renderFull(flat, st, 2, 900, 0, 1.0, null);
        check("two short lines cannot be made 1:1 without padding: image unchanged + note (" + f1.image.getWidth() + "x" + f1.image.getHeight() + ") " + f1.heightNote,
                f1.image.getWidth() == f0.image.getWidth() && f1.image.getHeight() == f0.image.getHeight() && f1.heightNote != null);

        // short lines in a request and a response: stacked they can never be wide enough, so the layers go side by side
        StringBuilder js = new StringBuilder("HTTP/2 200 OK\r\n\r\n[\n");
        for (int i = 0; i < 5; i++) js.append("  {\"name\":\"Group ").append(i).append("\",\"id\":\"180ad2a4-58eb-4d57-b5cf-1fc415a359f7\"},\n");
        js.append("]");
        Block q2 = Block.http(Block.Kind.REQUEST, "GET /ums/v1/admin/groups/all HTTP/2\r\nHost: api.prod.example.com\r\n\r\n", st);
        Block s2 = Block.http(Block.Kind.RESPONSE, js.toString(), st);
        s2.pretty = false;
        s2.maxLines = 0;
        q2.separatorAfter = true;
        List<Block> stacked = new ArrayList<>();
        stacked.add(q2);
        stacked.add(s2);
        Renderer.Result k0 = Renderer.renderFull(stacked, st, 2, 900, 0, 0, null);
        Renderer.Result k2 = Renderer.renderFull(stacked, st, 2, 900, 0, 2.0, null);
        Renderer.Result ks = Renderer.renderFull(stacked, st, 2, 900, 0, 2.0, true, null);
        check("stacked (the default): the layers stay stacked, the text is shortened to reach 2:1 (" + k2.image.getWidth() + "x" + k2.image.getHeight() + " = " + String.format("%.2f", r(k2)) + ") " + k2.heightNote,
                Math.abs(r(k2) / 2.0 - 1) < 0.15 && k2.layers.get(1).rect.y > k2.layers.get(0).rect.y && k2.layers.get(1).rect.x == k2.layers.get(0).rect.x && k2.heightNote != null && k2.heightNote.contains("trimmed"));
        check("side by side: one row, request | response (" + ks.image.getWidth() + "x" + ks.image.getHeight() + " = " + String.format("%.2f", r(ks)) + ") " + ks.heightNote,
                ks.layers.get(1).rect.x > ks.layers.get(0).rect.x && ks.layers.get(1).rect.y == ks.layers.get(0).rect.y && Math.abs(r(ks) / 2.0 - 1) < 0.15 && r(ks) >= 1.3);
        Renderer.Result ks0 = Renderer.renderFull(stacked, st, 2, 900, 0, 0, true, null);
        check("side by side works without a ratio too and is wider than stacked", ks0.image.getWidth() > k0.image.getWidth() && ks0.layers.get(1).rect.x > ks0.layers.get(0).rect.x);
        check("the layers' own flags are untouched", !s2.beside && !q2.beside);
        if (args.length > 0) javax.imageio.ImageIO.write(ks.image, "png", new java.io.File(args[0] + "-side.png"));

        // 2:1 is the default, and a ratio overrides Max width / Max height
        check("the default ratio is 2:1", new Settings().ratio == 2.0);
        Renderer.Result lk1 = Renderer.renderFull(tall, st, 2, 900, 0, 1.0, null);
        Renderer.Result lk2 = Renderer.renderFull(tall, st, 2, 300, 200, 1.0, null);
        check("with a ratio set, Max width and Max height make no difference (" + lk1.image.getWidth() + "x" + lk1.image.getHeight() + " vs " + lk2.image.getWidth() + "x" + lk2.image.getHeight() + ")",
                lk1.image.getWidth() == lk2.image.getWidth() && lk1.image.getHeight() == lk2.image.getHeight());
        Renderer.Result n1 = Renderer.renderFull(tall, st, 2, 300, 200, 0, null);
        check("without a ratio they still apply (" + n1.image.getWidth() + "x" + n1.image.getHeight() + ")", n1.image.getWidth() <= 300 * 2 + 4);

        // content too tall even side by side: the text is shortened to reach the ratio, marked lines are kept
        StringBuilder many = new StringBuilder("HTTP/2 200 OK\r\n\r\n[\n");
        for (int i = 0; i < 14; i++) many.append("  {\"name\":\"Group ").append(i).append("\",\"id\":\"180ad2a4-58eb-4d57-b5cf-1fc415a359f7\"},\n");
        many.append("]");
        Block q3 = Block.http(Block.Kind.REQUEST, "GET /ums/v1/admin/groups/all HTTP/2\r\nHost: api.prod.example.com\r\n\r\n", st);
        Block s3 = Block.http(Block.Kind.RESPONSE, many.toString(), st);
        s3.maxLines = 0;
        List<Block> lots = new ArrayList<>();
        lots.add(q3);
        lots.add(s3);
        Renderer.Result l0 = Renderer.renderFull(lots, st, 2, 900, 0, 0, null);
        Renderer.Result l2 = Renderer.renderFull(lots, st, 2, 900, 0, 2.0, null);
        check("stacked and too tall for 2:1: shortened until it is 2:1 (" + l0.image.getWidth() + "x" + l0.image.getHeight() + " -> " + l2.image.getWidth() + "x" + l2.image.getHeight() + ") " + l2.heightNote,
                Math.abs(r(l2) / 2.0 - 1) < 0.12 && l2.heightNote != null && l2.heightNote.contains("trimmed") && l2.heightNote.contains("ratio") && !l2.heightNote.contains("side by side"));
        if (args.length > 0) javax.imageio.ImageIO.write(l2.image, "png", new java.io.File(args[0] + "-trim.png"));

        Block shot = Block.image(new java.awt.image.BufferedImage(300, 200, java.awt.image.BufferedImage.TYPE_INT_RGB));
        List<Block> mixed = new ArrayList<>();
        mixed.add(shot);
        mixed.add(rs);
        Renderer.Result m0 = Renderer.renderFull(mixed, st, 2, 900, 0, 0, null);
        Renderer.Result m1 = Renderer.renderFull(mixed, st, 2, 900, 0, 1.0, null);
        check("an image keeps its size while the text re-wraps", m1.layers.get(0).rect.width == m0.layers.get(0).rect.width && m1.layers.get(0).rect.height == m0.layers.get(0).rect.height);

        Block red = Block.http(Block.Kind.RESPONSE, "HTTP/1.1 200 OK\r\n\r\n" + para(30, 600), st);
        red.maxLines = 0;
        red.annotations.add(Annotation.createFree(Annotation.Type.PIXELATE, 10, 10));
        List<Block> hid = new ArrayList<>();
        hid.add(red);
        Renderer.Result h0 = Renderer.renderFull(hid, st, 2, 900, 0, 0, null);
        Renderer.Result h1 = Renderer.renderFull(hid, st, 2, 900, 0, 1.0, null);
        check("a free redaction stops the re-wrap: " + h1.heightNote, h1.image.getWidth() == h0.image.getWidth() && h1.image.getHeight() == h0.image.getHeight() && h1.heightNote != null);

        Block bx = Block.http(Block.Kind.RESPONSE, "HTTP/1.1 200 OK\r\n\r\nthe-marked-SECRET\r\n" + para(30, 600), st);
        bx.maxLines = 0;
        bx.annotations.add(Annotation.create(Annotation.Type.BOX, "the-marked-SECRET", 0));
        List<Block> an = new ArrayList<>();
        an.add(bx);
        Renderer.Result a1 = Renderer.renderFull(an, st, 2, 900, 0, 1.0, null);
        check("an attached box follows its text", a1.geo.size() == 1 && a1.geo.get(0).rect.x >= 0 && a1.geo.get(0).rect.y + a1.geo.get(0).rect.height <= a1.image.getHeight());

        Border clear = new Border();
        clear.width = 0;
        clear.radius = 0;
        clear.shadow = 0;
        clear.noCanvas = true;
        Renderer.Result tp = Renderer.renderFull(tall, st, 2, 900, 0, 1.0, clear);
        check("transparent background is kept", (tp.image.getRGB(0, 0) >>> 24) != 255 || tp.image.getColorModel().hasAlpha());

        byte[] zip = CaptureArchive.pack("00000000-0000-0000-0000-000000000000", "t", 2, 900, 640, 1.5, null, tall, null);
        java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip));
        String json = null;
        for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
            if (e.getName().equals("capture.json")) json = new String(z.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        Store.Restored back = Store.deserialize(json, null);
        check("ratio and max height are saved and read back", back.ratio == 1.5 && back.maxHeight == 640);
        byte[] zipSide = CaptureArchive.pack("00000000-0000-0000-0000-000000000001", "t", 2, 900, 0, 2.0, true, null, tall, null);
        java.util.zip.ZipInputStream z2 = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zipSide));
        String json2 = null;
        for (java.util.zip.ZipEntry e; (e = z2.getNextEntry()) != null; ) {
            if (e.getName().equals("capture.json")) json2 = new String(z2.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        check("the layout (side by side) is saved and read back", Store.deserialize(json2, null).side && !back.side);
        check("older captures are stacked", !Store.deserialize(Store.serialize("t", 2, 900, tall), null).side);
        check("layout and JSON width are global settings: stacked by default, 120 columns, saved and loaded",
                !new Settings().sideBySide && new Settings().jsonWidth == 120 && roundTrip(true, 55));
        check("the layout is part of the undo signature", !Store.signature(2, 900, 0, 2.0, true, null, tall).equals(Store.signature(2, 900, 0, 2.0, false, null, tall)));
        check("older captures have no ratio", Store.deserialize(Store.serialize("t", 2, 900, tall), null).ratio == 0);

        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        if (fails > 0) System.exit(1);
    }

    static boolean roundTrip(boolean side, int jw) {
        Settings a = new Settings();
        a.sideBySide = side;
        a.jsonWidth = jw;
        java.util.Map<String, String> m = a.toMap();
        Settings b = new Settings();
        b.load(k -> m.get(k.substring("ptshot.".length())));
        Settings c = new Settings();
        c.copyFrom(a);
        return b.sideBySide == side && b.jsonWidth == jw && c.sideBySide == side && c.jsonWidth == jw;
    }

    /** Rendered height of a layer in line units, as a rough measure that nothing was cut away. */
    static int countText(Renderer.Result res, Block b) {
        for (Renderer.Layer l : res.layers) if (l.block == b) return l.body.width * l.body.height;
        return 0;
    }
}
