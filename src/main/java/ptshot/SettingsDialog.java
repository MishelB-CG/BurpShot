package ptshot;

import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.Window;
import java.io.File;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

/** Global defaults. Changes apply live to every capture and are persisted by the extension. */
final class SettingsDialog {
    private SettingsDialog() {}

    private static JSpinner spin(int v, int min, int max) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, 1));
    }

    static void open(Window owner, Settings st, Runnable changed) {
        JDialog d = new JDialog(owner, "BurpShot - global settings", Dialog.ModalityType.MODELESS);
        d.getContentPane().add(panel(st, changed, () -> d, () -> {
            d.dispose();
            open(owner, st, changed); // rebuild the dialog with the imported values
        }), BorderLayout.CENTER);
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton close = new JButton("Close");
        close.addActionListener(e -> d.dispose());
        bottom.add(close);
        d.getContentPane().add(bottom, BorderLayout.SOUTH);
        d.setSize(560, 720);
        d.setLocationRelativeTo(owner);
        d.setVisible(true);
    }

    /**
     * The settings controls (fonts, colours, spacing, defaults, syntax colours, export / import) as one panel: shown in Burp's own
     * Settings window and, where there is no Burp (tests), in a dialog. {@code window} gives the window to put file dialogs over;
     * {@code closeAction} runs after an import so the panel can be rebuilt with the imported values.
     */
    static JPanel panel(Settings st, Runnable changed, java.util.function.Supplier<java.awt.Component> window, Runnable rebuild) {
        return panel(st, changed, window, rebuild, null);
    }

    /** {@code extra} (may be null) is a further section placed after the defaults: the AI agent access lists. */
    static JPanel panel(Settings st, Runnable changed, java.util.function.Supplier<java.awt.Component> window, Runnable rebuild, java.awt.Component extra) {
        Form f = new Form();

        // the callbacks need the editors themselves, so build via holder arrays
        final FontEditor[] fe = new FontEditor[2];
        fe[0] = new FontEditor(false, () -> {
            st.labelFont = fe[0].value();
            changed.run();
        });
        fe[1] = new FontEditor(false, () -> {
            st.bodyFont = fe[1].value();
            changed.run();
        });
        fe[0].load(null, st.labelFont);
        fe[1].load(null, st.bodyFont);

        f.span(Txt.heading("Label font", " (\"Request\" / \"Response\" / custom headers). Default: Calibri, red"));
        f.span(fe[0]);
        JSpinner ratio = new JSpinner(new SpinnerNumberModel(st.labelRatio, 0.0, 4.0, 0.1));
        ratio.setToolTipText("Label size = body font size x this value, so labels keep their proportion when Burp's font is large or small. 0 = use the fixed size above.");
        ratio.addChangeListener(e -> {
            st.labelRatio = ((Number) ratio.getValue()).doubleValue();
            changed.run();
        });
        f.row("Label size = body size \u00d7 (0 = fixed size above)", ratio);
        f.span(Txt.heading("Body font", " (default: Burp's message-editor font)"));
        f.span(fe[1]);

        f.span(Txt.heading("Colours", ""));
        ColorButton[] cb = new ColorButton[2];
        cb[0] = new ColorButton(st.background, () -> {
            st.background = cb[0].get();
            changed.run();
        });
        cb[1] = new ColorButton(st.sepColor, () -> {
            st.sepColor = cb[1].get();
            changed.run();
        });
        f.row("Image background", cb[0]);
        f.row("Separator line colour", cb[1]);

        JSpinner sw = spin(st.sepWidth, 1, 20), mg = spin(st.margin, 0, 100), rg = spin(st.rowGap, 0, 100),
                cg = spin(st.colGap, 0, 200), lg = spin(st.labelGap, 0, 50), wc = spin(st.wrapCols, 0, 500),
                ml = spin(st.maxLines, 0, 600), mwd = spin(st.maxWidth, 0, 5000), mhd = spin(st.maxHeight, 0, 20000);
        JSpinner sc = new JSpinner(new SpinnerNumberModel(st.scale, 1.0, 4.0, 0.5));
        JCheckBox wrap = new JCheckBox("Wrap long lines by default (off = cut with ...)", st.wrap);
        sw.addChangeListener(e -> {
            st.sepWidth = (Integer) sw.getValue();
            changed.run();
        });
        mg.addChangeListener(e -> {
            st.margin = (Integer) mg.getValue();
            changed.run();
        });
        rg.addChangeListener(e -> {
            st.rowGap = (Integer) rg.getValue();
            changed.run();
        });
        cg.addChangeListener(e -> {
            st.colGap = (Integer) cg.getValue();
            changed.run();
        });
        lg.addChangeListener(e -> {
            st.labelGap = (Integer) lg.getValue();
            changed.run();
        });
        wc.addChangeListener(e -> {
            st.wrapCols = (Integer) wc.getValue();
            changed.run();
        });
        ml.addChangeListener(e -> {
            st.maxLines = (Integer) ml.getValue();
            changed.run();
        });
        sc.addChangeListener(e -> {
            st.scale = ((Number) sc.getValue()).doubleValue();
            changed.run();
        });
        javax.swing.JComboBox<String> rtb = Ratio.box(st.ratio);
        final String lockedTip = "Locked while a ratio is set: the ratio decides the shape. Set the ratio to Off to use it.";
        Runnable lockSize = () -> { // max width / height do not apply while a ratio is set
            boolean free = st.ratio <= 0;
            mwd.setEnabled(free);
            mhd.setEnabled(free);
            mwd.setToolTipText(free ? null : lockedTip);
            mhd.setToolTipText(free ? null : lockedTip);
        };
        lockSize.run();
        rtb.addActionListener(e -> {
            st.ratio = Ratio.value(rtb);
            lockSize.run();
            changed.run();
        });
        mhd.addChangeListener(e -> {
            st.maxHeight = (Integer) mhd.getValue();
            changed.run();
        });
        mwd.addChangeListener(e -> {
            st.maxWidth = (Integer) mwd.getValue();
            changed.run();
        });
        wrap.addActionListener(e -> {
            st.wrap = wrap.isSelected();
            changed.run();
        });
        f.span(Txt.heading("Spacing", " (1x pixels)"));
        f.row("Separator thickness", sw);
        f.row("Outer margin", mg);
        f.row("Gap between rows", rg);
        f.row("Gap between side-by-side blocks", cg);
        f.row("Gap between label and body", lg);
        f.span(Txt.heading("Defaults for NEW captures", " (existing blocks keep their own values)"));
        f.row("Max screenshot width px (0 = off)", mwd);
        f.row("Max screenshot height px (0 = off)", mhd);
        f.row("Screenshot ratio width:height (Off = free)", rtb);
        JCheckBox sbs = new JCheckBox("Side by side: request | response in one row (off = stacked)", st.sideBySide);
        sbs.setToolTipText("The layout of NEW captures. A capture is either all stacked or all side by side, never both; each capture has its own toggle.");
        sbs.addActionListener(e -> {
            st.sideBySide = sbs.isSelected();
            changed.run();
        });
        f.span(sbs);
        JSpinner jw = spin(st.jsonWidth, 0, 400);
        jw.setToolTipText("In the Pretty view, JSON objects and arrays that fit in this many characters stay on one line, so there are no lines with only a bracket. 0 = one value per line, like Burp. Applies when a Pretty view is made.");
        jw.addChangeListener(e -> {
            st.jsonWidth = (Integer) jw.getValue();
            changed.run();
        });
        f.row("JSON line width in the Pretty view (0 = one value per line)", jw);
        f.row("Wrap at columns (0 = off)", wc);
        f.row("Max lines per block (0 = all)", ml);
        f.span(wrap);
        f.row("Output scale (pixel density)", sc);

        f.span(Txt.heading("Syntax colours", " (Burp light theme by default)"));
        ColorButton[] sy = new ColorButton[st.syn.length];
        for (int i = 0; i < sy.length; i++) {
            final int k = i;
            sy[i] = new ColorButton(st.syn[i], () -> {
                st.syn[k] = sy[k].get();
                changed.run();
            });
            f.row(Settings.SYN_NAMES[i], sy[i]);
        }

        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton exp = new JButton("Export settings...");
        exp.setToolTipText("Save these global settings (fonts, colours, spacing, defaults, syntax colours) to a file");
        exp.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("Export BurpShot settings");
            fc.setSelectedFile(new File("burpshot-settings.json"));
            if (fc.showSaveDialog(window.get()) != JFileChooser.APPROVE_OPTION) return;
            File out = fc.getSelectedFile();
            if (!out.getName().toLowerCase().endsWith(".json")) out = new File(out.getPath() + ".json");
            if (out.exists() && JOptionPane.showConfirmDialog(window.get(), out.getName() + " already exists. Replace it?", "Export settings", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            try {
                SettingsFile.export(out, st);
                JOptionPane.showMessageDialog(window.get(), "Settings saved to " + out.getName());
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(window.get(), "Could not save the settings: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()), "Export settings", JOptionPane.ERROR_MESSAGE);
            }
        });
        if (extra != null) {
            f.span(Txt.heading("AI agent access (MCP)", " - Proxy history, per domain"));
            f.span(extra);
        }
        JButton imp = new JButton("Import settings...");
        imp.setToolTipText("Replace these global settings with the ones from a file exported by BurpShot");
        imp.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setDialogTitle("Import BurpShot settings");
            if (fc.showOpenDialog(window.get()) != JFileChooser.APPROVE_OPTION) return;
            Settings loaded;
            try {
                loaded = SettingsFile.read(fc.getSelectedFile());
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(window.get(), ex.getMessage() == null ? "The file could not be read." : ex.getMessage(), "Import settings", JOptionPane.ERROR_MESSAGE);
                return;
            }
            if (JOptionPane.showConfirmDialog(window.get(), "Replace your current global settings with the ones in " + fc.getSelectedFile().getName() + "?\n(Existing captures keep their own per-layer values.)",
                    "Import settings", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            st.copyFrom(loaded);
            changed.run();
            rebuild.run(); // rebuild with the imported values
        });
        south.add(exp);
        south.add(imp);
        JPanel all = new JPanel(new BorderLayout());
        all.add(Ui.fast(new JScrollPane(f.top())), BorderLayout.CENTER);
        all.add(south, BorderLayout.SOUTH);
        return all;
    }
}
