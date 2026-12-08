package ptshot;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.text.AttributedString;
import java.util.HashMap;
import java.util.Map;

/**
 * Font fallback for text in any script (Hebrew, Arabic, Cyrillic, Greek, Thai, CJK ...). A physical font such as Consolas has
 * no Hebrew glyphs and Java then draws empty boxes; here each character the font cannot show is drawn in an installed font that
 * can. Drawing goes through an attributed string, so right-to-left text is also laid out in the right order.
 */
final class Glyphs {
    private Glyphs() {
    }

    private static final String[] PREFERRED = {"Segoe UI", "Arial", "Tahoma", "Microsoft Sans Serif", "Arial Unicode MS",
        "Nirmala UI", "Leelawadee UI", "Microsoft YaHei", "Yu Gothic", "Malgun Gothic", "MS Gothic", "SimSun",
        "Noto Sans", "Noto Sans CJK JP", "DejaVu Sans", "Liberation Sans", "Arial Hebrew", "Helvetica", "Dialog"};

    private static final Map<Character.UnicodeScript, String> CACHE = new HashMap<>();
    private static String[] families;

    /** True when the text needs more than the plain font path: missing glyphs or right-to-left characters. */
    static boolean complex(Font f, String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x590) { // Latin and friends: only the font's own coverage matters
                if (cp >= 32 && !f.canDisplay(cp)) return true;
                continue;
            }
            return true;
        }
        return false;
    }

    private static synchronized String familyFor(int cp, int style) {
        Character.UnicodeScript sc;
        try {
            sc = Character.UnicodeScript.of(cp);
        } catch (Exception e) {
            return null;
        }
        if (CACHE.containsKey(sc)) return CACHE.get(sc);
        String hit = null;
        for (String p : PREFERRED) {
            if (new Font(p, style, 12).canDisplay(cp) && new Font(p, style, 12).getFamily().equalsIgnoreCase(p)) {
                hit = p;
                break;
            }
        }
        if (hit == null) {
            if (families == null) families = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            for (String fam : families) {
                if (new Font(fam, style, 12).canDisplay(cp)) {
                    hit = fam;
                    break;
                }
            }
        }
        CACHE.put(sc, hit);
        return hit;
    }

    private static AttributedString attr(Font f, String s) {
        AttributedString as = new AttributedString(s);
        as.addAttribute(TextAttribute.FONT, f);
        int style = f.getStyle();
        float size = f.getSize2D();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i), n = Character.charCount(cp);
            if (cp >= 32 && !f.canDisplay(cp)) {
                String fam = familyFor(cp, style);
                if (fam != null) {
                    as.addAttribute(TextAttribute.FONT, new Font(fam, style, 12).deriveFont(size), i, i + n);
                }
            }
            i += n;
        }
        return as;
    }

    /** Width of a string, with fallback fonts. */
    static double width(Font f, FontRenderContext frc, String s) {
        if (s.isEmpty()) return 0;
        if (!complex(f, s)) return f.getStringBounds(s, frc).getWidth();
        return new TextLayout(attr(f, s).getIterator(), frc).getAdvance();
    }

    /** Draws a string at (x, baseline) in the graphics' current colour, with fallback fonts. */
    static void draw(Graphics2D g, Font f, String s, float x, float y) {
        if (s.isEmpty()) return;
        if (!complex(f, s)) {
            g.drawString(s, x, y);
            return;
        }
        g.drawString(attr(f, s).getIterator(), x, y);
    }

    /** A font for a text area: the preferred one when it shows everything, otherwise an installed family that does. */
    static Font coverFont(Font f, String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= 32 && !f.canDisplay(cp)) {
                String fam = familyFor(cp, f.getStyle());
                if (fam != null) return new Font(fam, f.getStyle(), f.getSize());
            }
        }
        return f;
    }
}
