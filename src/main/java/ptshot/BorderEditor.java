package ptshot;

import java.awt.Color;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/** Edits one {@link Border}: on/off, colour, width, curvature and shadow. Used for a layer and for the whole capture. */
final class BorderEditor extends JPanel {
    private final JCheckBox on = new JCheckBox("Draw a border");
    private final ColorButton color;
    private final JSpinner width = spin(2, Border.MAX_WIDTH), radius = spin(0, Border.MAX_RADIUS), shadow = spin(0, Border.MAX_SHADOW);
    private final JSlider widthS = slider(Border.MAX_WIDTH), radiusS = slider(Border.MAX_RADIUS), shadowS = slider(Border.MAX_SHADOW);
    private final Runnable onChange;
    private boolean loading;

    BorderEditor(Runnable onChange) {
        super(new GridBagLayout());
        this.onChange = onChange;
        color = new ColorButton(Color.BLACK, this::changed);
        on.addActionListener(e -> {
            if (on.isSelected() && width.getValue().equals(0) && ((Number) shadow.getValue()).intValue() == 0) width.setValue(2);
            enableAll();
            changed();
        });
        link(width, widthS);
        link(radius, radiusS);
        link(shadow, shadowS);
        int y = 0;
        add(on, 0, y++, 3);
        addRow("Border color", color, null, y++);
        addRow("Border width (px)", width, widthS, y++);
        addRow("Border curvature (px)", radius, radiusS, y++);
        addRow("Shadow (%)", shadow, shadowS, y++);
        javax.swing.JButton preset = new javax.swing.JButton("Drop shadow preset");
        preset.setToolTipText("A soft shadow with a thin black border");
        preset.addActionListener(e -> {
            loading = true;
            on.setSelected(true);
            width.setValue(1);
            shadow.setValue(45);
            loading = false;
            enableAll();
            changed();
        });
        add(preset, 0, y, 3);
        enableAll();
    }

    private static JSpinner spin(int v, int max) {
        return new JSpinner(new SpinnerNumberModel(v, 0, max, 1));
    }

    private static JSlider slider(int max) {
        JSlider s = new JSlider(0, max, 0);
        s.setFocusable(false);
        return s;
    }

    private void link(JSpinner sp, JSlider sl) {
        sp.addChangeListener(e -> {
            sl.setValue(((Number) sp.getValue()).intValue());
            changed();
        });
        sl.addChangeListener(e -> {
            if (((Number) sp.getValue()).intValue() != sl.getValue()) sp.setValue(sl.getValue());
        });
    }

    private void add(java.awt.Component c, int x, int y, int span) {
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = x;
        g.gridy = y;
        g.gridwidth = span;
        g.anchor = GridBagConstraints.WEST;
        g.insets = new Insets(3, 4, 3, 4);
        super.add(c, g);
    }

    private void addRow(String label, java.awt.Component field, java.awt.Component extra, int y) {
        add(new JLabel(label), 0, y, 1);
        add(field, 1, y, extra == null ? 2 : 1);
        if (extra != null) add(extra, 2, y, 1);
    }

    private void enableAll() {
        boolean e = on.isSelected();
        color.setEnabled(e);
        for (java.awt.Component c : new java.awt.Component[]{width, radius, shadow, widthS, radiusS, shadowS}) c.setEnabled(e);
    }

    private void changed() {
        if (!loading) onChange.run();
    }

    /** Shows {@code b}; null means no border. Does not call the change listener. */
    void load(Border b) {
        loading = true;
        on.setSelected(b != null && !b.strokeNone());
        Border v = b == null ? new Border() : b;
        color.set(v.color);
        width.setValue(v.width);
        radius.setValue(v.radius);
        shadow.setValue(v.shadow);
        enableAll();
        loading = false;
    }

    /** The border as edited, or null if switched off (or invisible). */
    Border value() {
        if (!on.isSelected()) return null;
        Border b = new Border();
        b.color = color.get();
        b.width = ((Number) width.getValue()).intValue();
        b.radius = ((Number) radius.getValue()).intValue();
        b.shadow = ((Number) shadow.getValue()).intValue();
        b.clamp();
        return b.strokeNone() ? null : b;
    }

    /** A modal dialog for the whole-capture border. Changes are applied live through {@code live}; Cancel restores {@code current}. */
    static void edit(java.awt.Component parent, String title, Border current, java.util.function.Consumer<Border> live) {
        showDialog(parent, title, current == null ? null : current.copy(), live);
    }

    private static void showDialog(java.awt.Component parent, String title, Border original, java.util.function.Consumer<Border> live) {
        java.awt.Window w = Ui.window(parent);
        javax.swing.JDialog d = new javax.swing.JDialog(w, title, java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        final BorderEditor[] ed = new BorderEditor[1];
        // the canvas behind the layers (whole-capture only): on/off + colour
        final JCheckBox clear = new JCheckBox("No background (transparent PNG)");
        final JCheckBox own = new JCheckBox("Own background colour for this capture");
        final ColorButton[] cv = new ColorButton[1];
        final boolean[] quiet = {true};
        final Runnable[] push = new Runnable[1];
        cv[0] = new ColorButton(original != null && original.canvas != null ? original.canvas : Color.WHITE, () -> push[0].run());
        push[0] = () -> {
            cv[0].setEnabled(own.isSelected() && !clear.isSelected());
            own.setEnabled(!clear.isSelected());
            if (quiet[0]) return;
            Border b = ed[0].value();
            boolean any = clear.isSelected() || own.isSelected();
            if (b == null && any) {
                b = new Border();
                b.width = 0;
            }
            if (b != null) {
                b.noCanvas = clear.isSelected();
                b.canvas = own.isSelected() ? cv[0].get() : null;
            }
            live.accept(b == null || b.isNone() ? null : b);
        };
        ed[0] = new BorderEditor(() -> push[0].run());
        ed[0].load(original);
        clear.setSelected(original != null && original.noCanvas);
        own.setSelected(original != null && original.canvas != null);
        clear.addActionListener(e -> push[0].run());
        own.addActionListener(e -> push[0].run());
        JPanel canvasP = new JPanel(new GridBagLayout());
        canvasP.setBorder(javax.swing.BorderFactory.createTitledBorder("Background"));
        GridBagConstraints gc = new GridBagConstraints();
        gc.anchor = GridBagConstraints.WEST;
        gc.insets = new Insets(2, 4, 2, 4);
        gc.gridx = 0;
        gc.gridy = 0;
        gc.gridwidth = 2;
        canvasP.add(clear, gc);
        gc.gridy = 1;
        gc.gridwidth = 1;
        canvasP.add(own, gc);
        gc.gridx = 1;
        canvasP.add(cv[0], gc);
        clear.setToolTipText("The capture has no background behind the layers; the exported PNG is transparent there");
        own.setToolTipText("Use a colour for this capture instead of the global background colour from the settings");
        push[0].run(); // only updates which controls are enabled (quiet)
        quiet[0] = false;
        boolean[] ok = {false};
        javax.swing.JButton okB = new javax.swing.JButton("OK"), cancel = new javax.swing.JButton("Cancel");
        okB.addActionListener(e -> {
            ok[0] = true;
            d.dispose();
        });
        cancel.addActionListener(e -> d.dispose());
        JPanel south = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 6, 6));
        south.add(okB);
        south.add(cancel);
        d.getContentPane().add(canvasP, java.awt.BorderLayout.NORTH);
        d.getContentPane().add(ed[0], java.awt.BorderLayout.CENTER);
        d.getContentPane().add(south, java.awt.BorderLayout.SOUTH);
        d.getRootPane().setDefaultButton(okB);
        d.pack();
        d.setLocationRelativeTo(parent);
        d.setVisible(true);
        if (!ok[0]) live.accept(original == null ? null : original.copy()); // cancelled: put the old look back
    }
}
