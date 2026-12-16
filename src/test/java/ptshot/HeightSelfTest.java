package ptshot;

import java.util.ArrayList;
import java.util.List;

public class HeightSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    public static void main(String[] args) throws Exception {
        Settings st = new Settings();
        StringBuilder body = new StringBuilder("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n");
        for (int i = 0; i < 200; i++) body.append(i == 150 ? "the-marked-SECRET line\n" : "filler line " + i + "\n");
        Block rq = Block.http(Block.Kind.REQUEST, "GET /a HTTP/1.1\r\nHost: x.example\r\n\r\n", st);
        Block rs = Block.http(Block.Kind.RESPONSE, body.toString(), st);
        rs.maxLines = 0;
        rs.annotations.add(Annotation.create(Annotation.Type.BOX, "the-marked-SECRET", 0));
        List<Block> blocks = new ArrayList<>();
        blocks.add(rq);
        blocks.add(rs);

        Renderer.Result free = Renderer.renderFull(blocks, st, 2, 900, 0, null);
        Renderer.Result cut = Renderer.renderFull(blocks, st, 2, 900, 500, null);
        check("unlimited is tall and says nothing", free.image.getHeight() > 2000 && free.heightNote == null);
        check("limited fits (" + cut.image.getHeight() + " <= 1000): " + cut.heightNote, cut.image.getHeight() <= 1000 && cut.heightNote != null);
        check("width is unchanged or narrower", cut.image.getWidth() <= free.image.getWidth());
        check("the boxed line is still there", cut.geo.size() == 1 && cut.geo.get(0).rect != null
                && cut.geo.get(0).rect.y + cut.geo.get(0).rect.height <= cut.image.getHeight());
        check("the text itself is not changed", rs.shown().contains("filler line 100"));
        if (args.length > 0) javax.imageio.ImageIO.write(cut.image, "png", new java.io.File(args[0]));

        Annotation red = Annotation.createFree(Annotation.Type.PIXELATE, 10, 10);
        rq.annotations.add(red);
        Renderer.Result kept = Renderer.renderFull(blocks, st, 2, 900, 500, null);
        check("a free redaction stops trimming: " + kept.heightNote, kept.image.getHeight() == free.image.getHeight() && kept.heightNote != null);
        rq.annotations.remove(red);

        byte[] zip = CaptureArchive.pack("00000000-0000-0000-0000-000000000000", "t", 2, 900, 640, null, blocks, null);
        java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip));
        String json = null;
        for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
            if (e.getName().equals("capture.json")) json = new String(z.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        check("max height is saved and read back", json != null && Store.deserialize(json, null).maxHeight == 640);
        check("older captures have no limit", Store.deserialize(Store.serialize("t", 2, 900, blocks), null).maxHeight == 0);

        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
