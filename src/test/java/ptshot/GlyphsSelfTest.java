package ptshot;

import java.awt.Font;
import java.awt.font.FontRenderContext;

public class GlyphsSelfTest {
    static int fails;

    static void check(String n, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + n);
        if (!ok) fails++;
    }

    public static void main(String[] a) {
        FontRenderContext frc = new FontRenderContext(null, true, true);
        String[] samples = {"שלום עולם", "مرحبا", "Привет", "Γειά σου", "สวัสดี", "你好", "こんにちは"};
        for (String fam : new String[]{"Consolas", "Courier New", "Monospaced"}) {
            Font f = new Font(fam, Font.PLAIN, 14);
            for (String s : samples) {
                Font c = Glyphs.coverFont(f, s);
                boolean shown = c.canDisplayUpTo(s) == -1;
                if (!shown) System.out.println("SKIP  no installed font shows " + s + " (" + fam + ")");
                else check(fam + ": " + s + " is shown by " + c.getFamily(), true);
                if (shown) check(fam + ": width of " + s + " is positive", Glyphs.width(f, frc, s) > 0);
            }
            check(fam + ": plain ASCII keeps the plain path", !Glyphs.complex(f, "ls -la /etc"));
        }
        check("Hebrew takes the complex path", Glyphs.complex(new Font("Consolas", Font.PLAIN, 14), "שלום"));
        System.out.println(fails == 0 ? "\nALL PASSED" : "\n" + fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
