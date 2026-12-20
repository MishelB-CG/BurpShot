package ptshot;

import java.util.Locale;
import javax.swing.JComboBox;

/** Aspect ratio (width : height) of the finished capture: 0 = free. Written as "4:3", "16:9", "1.5" or "off". */
final class Ratio {
    private Ratio() {
    }

    static final double MIN = 0.2, MAX = 5;
    static final String[] PRESETS = {"Off", "1:1", "5:4", "4:3", "3:2", "16:10", "16:9", "2:1", "3:4", "2:3", "9:16"};

    /** Reads a ratio; returns 0 for off and for anything that is not a sensible ratio. Never throws. */
    static double parse(String s) {
        if (s == null) return 0;
        String t = s.trim().toLowerCase(Locale.ROOT).replace('x', ':').replace('/', ':').replace(',', '.');
        if (t.isEmpty() || t.equals("off") || t.equals("0") || t.equals("none")) return 0;
        try {
            double v;
            int i = t.indexOf(':');
            if (i > 0) v = Double.parseDouble(t.substring(0, i).trim()) / Double.parseDouble(t.substring(i + 1).trim());
            else v = Double.parseDouble(t);
            return clamp(v);
        } catch (Exception e) {
            return 0;
        }
    }

    static double clamp(double v) {
        if (!(v >= MIN)) return 0; // also catches NaN
        return Math.min(MAX, v);
    }

    static String format(double r) {
        if (!(r > 0)) return "Off";
        for (String p : PRESETS) {
            double v = parse(p);
            if (v > 0 && Math.abs(v - r) < 0.0005) return p;
        }
        return String.format(Locale.ROOT, "%.2f", r);
    }

    static JComboBox<String> box(double current) {
        JComboBox<String> b = new JComboBox<>(PRESETS);
        b.setEditable(true);
        b.setSelectedItem(format(current));
        b.setToolTipText("Aspect ratio width : height of the finished image (4:3, 16:9, 1.5 ...). The text re-wraps wider or narrower until the image has that shape "
                + "(nothing is scaled, trimmed or padded; it may go past Max width). Off = free.");
        return b;
    }

    static double value(JComboBox<String> b) {
        Object o = b.getSelectedItem();
        return parse(o == null ? "" : o.toString());
    }
}
