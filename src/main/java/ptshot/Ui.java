package ptshot;

import java.awt.Component;
import java.awt.Frame;
import java.awt.Window;
import javax.swing.SwingUtilities;

/** Dialog parents: always Burp's main window, so pop-ups appear on the right monitor (BApp Store requirement). */
final class Ui {
    private Ui() {}

    /** Burp's main frame (from the Montoya API); null outside Burp (tests). */
    static volatile Frame suite;

    /**
     * Scroll panes that hold forms scroll one pixel per wheel step by default (a long settings page takes ages to cross); this makes one wheel
     * notch move about three rows, and a click in the scroll bar track about a page.
     */
    static <T extends javax.swing.JScrollPane> T fast(T sp) {
        sp.getVerticalScrollBar().setUnitIncrement(24);
        sp.getVerticalScrollBar().setBlockIncrement(240);
        sp.getHorizontalScrollBar().setUnitIncrement(24);
        return sp;
    }

    static Window window(Component c) {
        Window w = c == null ? null : SwingUtilities.getWindowAncestor(c);
        return w != null ? w : suite;
    }
}
