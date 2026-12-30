package ptshot;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.FocusEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.text.DefaultCaret;

/** One screenshot being built: block list + per-block editor on the left, live preview on the right. */
final class CapturePanel extends JPanel {
    private static final Pattern HDR_PREFIX = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]+:\\s*");

    private final Settings st;
    private final Runnable onClose, openSettings, onChanged;
    private final DefaultListModel<Block> model = new DefaultListModel<>();
    private final JList<Block> list = new JList<>(model);
    private final PreviewPanel preview = new PreviewPanel();
    private PreviewPanel winPanel;
    private JFrame win;
    private Block cur;
    private boolean loading;
    private double scale;
    private int maxWidth, maxHeight;
    private double ratio;
    private boolean side;      // every layer in one row
    private JComboBox<String> ratioBox;
    private javax.swing.JCheckBox sideBox;
    private Border frame;   // border / curvature / shadow around the whole capture
    private BufferedImage last;
    /** Stable id of this capture in the saved data (set by the tab container). */
    String captureId;
    /** Tab title, for default file names (set by the tab container). */
    java.util.function.Supplier<String> titleSupplier = () -> "capture";
    private Renderer.Result lastRes;
    private final javax.swing.Timer timer;
    private final JLabel status = new JLabel(" ");
    private JTabbedPane tabs;
    private JSpinner scaleSpin, widthSpin, heightSpin;
    private JButton undoBtn, redoBtn;

    // undo / redo
    private static final class Snap {
        final List<Block> blocks = new ArrayList<>();
        double scale;
        int maxWidth, maxHeight, sel;
        double ratio;
        boolean side;
        Border frame;
        String sig;
    }

    private final java.util.ArrayDeque<Snap> undo = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<Snap> redo = new java.util.ArrayDeque<>();
    private Snap committed;
    private javax.swing.Timer histTimer;

    // content tab
    private JCheckBox incFirst, incHeaders, incBody;
    private javax.swing.JToggleButton viewPretty, viewRaw, filtersBtn;
    private TableEditor tableEd;
    private SearchBar search;
    private TerminalBar termBar;
    private java.awt.CardLayout cards;
    private JPanel centerCards;
    private JLabel filterSummary;
    private Checklist hdrList, parList;
    private JSpinner maxBody;
    private JTextArea ta;
    private JPanel filterPanel;
    // long bodies: the editor shows a window (slice) of the body that is moved with a scroll bar, the mouse wheel or "Go to"
    private JScrollPane taScroll;
    private JPanel viewBar;
    private JLabel viewInfo;
    private javax.swing.JScrollBar viewScroll;
    private JSpinner viewSizeSpin;
    private javax.swing.JComboBox<String> viewUnitBox;
    private JTextField viewGoto;
    private JButton viewAllBtn;
    private boolean viewAdjusting;

    // annotation tab
    private final DefaultListModel<Annotation> annModel = new DefaultListModel<>();
    private final JList<Annotation> annList = new JList<>(annModel);
    private ColorButton aColor;
    private JSpinner aWidth, aPad, aAngle, aLen, aHead, aDx, aDy, aStrength;
    private JCheckBox aFull, aBlock;
    private JComboBox<Annotation.Edge> aEdge;

    // style tab
    private JCheckBox showLabel, highlight, beside, sepAfter, wrap;
    private JTextField labelField;
    private JComboBox<String> align;
    private FontEditor labelFont, bodyFont;
    private OptColor bgOpt, sepOpt;
    private JSpinner sepWidth, wrapCols, maxLines, imgMax;
    private BorderEditor borderEd;

    CapturePanel(Settings st, List<Block> init, double scale, int maxWidth, Runnable onClose, Runnable openSettings, Runnable onChanged) {
        super(new BorderLayout());
        this.st = st;
        this.onClose = onClose;
        this.openSettings = openSettings;
        this.scale = scale;
        this.maxWidth = maxWidth;
        this.onChanged = onChanged;
        for (Block b : init) model.addElement(b);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JPanel leftPane = buildLeft();
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftPane, buildRight());
        // wide enough for the widest button row (so no button is clipped), but never more than ~60% of the screen
        int screenW = Toolkit.getDefaultToolkit().getScreenSize().width;
        split.setDividerLocation(Math.max(540, Math.min(leftPane.getPreferredSize().width + 14, (int) (screenW * 0.6))));
        split.setResizeWeight(0.0);
        split.setContinuousLayout(true);
        split.setOneTouchExpandable(true);
        split.setDividerSize(9);
        // the panels' natural minimum sizes are wide; without this the divider can't be dragged
        split.getLeftComponent().setMinimumSize(new Dimension(150, 100));
        split.getRightComponent().setMinimumSize(new Dimension(150, 100));
        add(split, BorderLayout.CENTER);
        timer = new javax.swing.Timer(120, e -> renderNow());
        timer.setRepeats(false);
        histTimer = new javax.swing.Timer(500, e -> commitHistory());
        histTimer.setRepeats(false);
        preview.setEditor(new PreviewPanel.Editor() {
            public void picked(Annotation a) {
                pickAnnotation(a);
            }

            public void begin() {
                commitHistory(); // everything before the drag becomes its own undo step
            }

            public void edited() {
                renderNow();
                loadAnn();
                onChanged.run();
                histTimer.restart();
            }

            public void end() {
                commitHistory();
                onChanged.run();
            }

            public void delete(Annotation a) {
                deleteAnnotation(a);
            }

            public void pickedBlock(Block b) {
                if (b != cur) list.setSelectedValue(b, true);
            }

            public void stroke(PaintTool t, java.util.List<java.awt.geom.Point2D> pts) {
                paintStroke(t, pts);
            }

            public void fill(double x1x, double y1x) {
                bucketFill(x1x, y1x);
            }

            public void marqueeDelete(Rectangle dev) {
                eraseRegion(dev);
            }

            public void marqueeCrop(Rectangle dev) {
                cropRegion(dev);
            }

            public void deleteBlock(Block b) {
                deleteLayer(b);
            }

            public void contextMenu(Component invoker, int x, int y, Annotation an, Block layer, java.awt.geom.Point2D at1x) {
                previewMenu(invoker, x, y, an, layer, at1x);
            }
        });
        installUndoKeys();
        installFindKey();
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) select(list.getSelectedValue());
        });
        annList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) loadAnn();
        });
        if (!model.isEmpty()) list.setSelectedIndex(0);
        renderNow();
        committed = snap();
        updateUndoButtons();
    }

    // ================================================================== layout

    private JPanel buildLeft() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 2));
        JScrollPane ls = new JScrollPane(list);
        ls.setPreferredSize(new Dimension(300, 104));
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createTitledBorder("Blocks (top to bottom)"));
        top.add(ls, BorderLayout.CENTER);
        top.add(blockButtons(), BorderLayout.SOUTH);
        tabs = new JTabbedPane();
        tabs.addTab("Content", contentTab());
        tabs.addTab("Annotations", annTab());
        tabs.addTab("Style & layout", styleTab());
        p.add(top, BorderLayout.NORTH);
        p.add(tabs, BorderLayout.CENTER);
        return p;
    }

    private JPanel blockButtons() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 2));
        JButton up = btn("\u25b2", "Move block up", e -> move(-1));
        JButton down = btn("\u25bc", "Move block down", e -> move(1));
        JButton addTxt = btn("+ Text / header", "Add a custom text block (use it for custom headers, footers, notes)", e -> addCustom());
        JButton addImg = btn("+ Image \u25be", "Add an image block (e.g. a rendered page)", null);
        addImg.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            JMenuItem f = new JMenuItem("From file...");
            f.addActionListener(x -> addImageFromFile());
            JMenuItem c = new JMenuItem("From clipboard");
            c.addActionListener(x -> addImageFromClipboard());
            m.add(f);
            m.add(c);
            m.show(addImg, 0, addImg.getHeight());
        });
        JButton dup = btn("Duplicate", "Duplicate selected block", e -> duplicate());
        JButton rem = btn("Remove", "Remove selected block", e -> remove());
        for (JButton b : new JButton[]{up, down, addTxt, addImg, dup, rem}) p.add(b);
        return p;
    }

    private JPanel contentTab() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        filterPanel = new JPanel();
        filterPanel.setLayout(new BoxLayout(filterPanel, BoxLayout.Y_AXIS));
        incFirst = new JCheckBox("First line", true);
        incHeaders = new JCheckBox("Headers", true);
        incBody = new JCheckBox("Body", true);
        viewPretty = new javax.swing.JToggleButton("Pretty", true);
        viewRaw = new javax.swing.JToggleButton("Raw");
        javax.swing.ButtonGroup vg = new javax.swing.ButtonGroup();
        for (javax.swing.JToggleButton t : new javax.swing.JToggleButton[]{viewPretty, viewRaw}) {
            vg.add(t);
            t.setFocusable(false);
            t.setMargin(new java.awt.Insets(5, 14, 5, 14));
            t.addActionListener(e -> viewChanged());
        }
        viewPretty.setToolTipText("Re-indent JSON, XML, HTML (with inline script and style), JavaScript and CSS bodies (like Burp's Pretty view)");
        viewRaw.setToolTipText("Show the body exactly as captured");
        for (JCheckBox c : new JCheckBox[]{incFirst, incHeaders, incBody}) c.addActionListener(e -> filtersChanged());
        hdrList = new Checklist("Headers");
        parList = new Checklist("Form parameters");
        maxBody = ispin(0, 0, 1_000_000, 100);
        maxBody.addChangeListener(e -> filtersChanged());

        // always visible: one slim row  [Pretty|Raw]  [> Filters]  summary
        JPanel bar = new JPanel(new BorderLayout(6, 0));
        JPanel barL = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JPanel seg = new JPanel(new GridLayout(1, 2, 0, 0));
        seg.add(viewPretty);
        seg.add(viewRaw);
        barL.add(seg);
        filtersBtn = new javax.swing.JToggleButton("Filters ▸");
        filtersBtn.setFocusable(false);
        filtersBtn.setMargin(new java.awt.Insets(5, 12, 5, 12));
        filtersBtn.setToolTipText("Choose which parts of the message are shown. Filters are applied on top of your manual edits (\"Reset text\" discards the edits).");
        barL.add(filtersBtn);
        filterSummary = new JLabel(" ");
        filterSummary.setFont(filterSummary.getFont().deriveFont(Font.ITALIC));
        filterSummary.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 4));
        bar.add(barL, BorderLayout.WEST);
        bar.add(filterSummary, BorderLayout.CENTER);

        // collapsed by default
        JPanel details = new JPanel();
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setVisible(false);
        JPanel inc = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        inc.add(new JLabel("Include:"));
        inc.add(incFirst);
        inc.add(incHeaders);
        inc.add(incBody);
        inc.add(new JLabel("  Body limit"));
        maxBody.setToolTipText("Cut the body after this many characters (0 = all)");
        inc.add(maxBody);
        inc.add(btn("Reset text", "Discard manual edits and rebuild the text from the captured message", e -> resetText()));
        JPanel lists = new JPanel(new GridLayout(1, 2, 4, 0));
        lists.add(hdrList);
        lists.add(parList);
        details.add(inc);
        details.add(lists);
        filtersBtn.addActionListener(e -> {
            details.setVisible(filtersBtn.isSelected());
            filtersBtn.setText(filtersBtn.isSelected() ? "Filters ▾" : "Filters ▸");
            filterPanel.revalidate();
        });
        filterPanel.add(bar);
        filterPanel.add(details);

        ta = new JTextArea();
        ta.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        ta.getDocument().addDocumentListener(new DocumentListener() { // text in any script: switch to a font that has its glyphs
            private boolean queued;
            void ch() {
                if (queued) return;
                queued = true;
                javax.swing.SwingUtilities.invokeLater(() -> {
                    queued = false;
                    Font cur = ta.getFont(); // keep the size the UI gave it (Burp scales it); only the family may change
                    Object keep = ta.getClientProperty("ptshot.baseFamily");
                    String fam = keep instanceof String ? (String) keep : cur.getFamily();
                    ta.putClientProperty("ptshot.baseFamily", fam);
                    Font want = Glyphs.coverFont(new Font(fam, cur.getStyle(), cur.getSize()), ta.getText());
                    if (!want.getFamily().equals(cur.getFamily())) ta.setFont(want);
                });
            }
            @Override public void insertUpdate(DocumentEvent e) { ch(); }
            @Override public void removeUpdate(DocumentEvent e) { ch(); }
            @Override public void changedUpdate(DocumentEvent e) { ch(); }
        });
        ta.setCaret(new DefaultCaret() {
            @Override
            public void setSelectionVisible(boolean v) {
                super.setSelectionVisible(true); // keep the selection visible while other controls have focus
            }

            @Override
            public void focusLost(FocusEvent e) {
                setVisible(false);
            }
        });
        ta.getDocument().addDocumentListener(new DocumentListener() {
            void ch(DocumentEvent ev) {
                if (loading || cur == null || cur.kind == Block.Kind.IMAGE || cur.kind == Block.Kind.TABLE) return;
                if (cur.kind == Block.Kind.TERMINAL) {
                    if (termBar.showCodes.isSelected()) {
                        cur.raw = Term.unshow(ta.getText());
                    } else { // the editor shows the text without its colour codes: apply the edit to the raw text underneath
                        try {
                            if (ev.getType() == DocumentEvent.EventType.INSERT) cur.raw = Term.insertClean(cur.raw, ev.getOffset(), ta.getText(ev.getOffset(), ev.getLength()));
                            else if (ev.getType() == DocumentEvent.EventType.REMOVE) cur.raw = Term.removeClean(cur.raw, ev.getOffset(), ev.getLength());
                        } catch (javax.swing.text.BadLocationException ex) {
                            cur.raw = Term.unshow(ta.getText());
                        }
                        final Block edited = cur;
                        SwingUtilities.invokeLater(() -> { // pasted escape codes / carriage returns: show the clean text again
                            if (cur != edited || termBar.showCodes.isSelected() || ta.getDocument().getLength() > 400_000) return;
                            String want = Term.clean(edited.raw);
                            if (!want.equals(ta.getText())) reloadTerminalEditor();
                        });
                    }
                    cur.text = Term.strip(cur.raw);
                } else {
                    if (cur.isHttp()) cur.applyEditorText(ta.getText());
                    else cur.text = ta.getText();
                }
                annList.repaint();
                refresh();
            }

            public void insertUpdate(DocumentEvent e) {
                ch(e);
            }

            public void removeUpdate(DocumentEvent e) {
                ch(e);
            }

            public void changedUpdate(DocumentEvent e) {
            }
        });

        search = new SearchBar(ta, new SearchBar.Hooks() {
            public boolean jumpLayer(int dir, java.util.regex.Pattern p) {
                return CapturePanel.this.jumpLayer(dir, p);
            }

            public boolean windowed() {
                return cur != null && cur.isHttp() && cur.windowed();
            }

            public String body() {
                return cur == null ? "" : cur.bodyString();
            }

            public int bodyOffset(int editorPos) {
                return cur == null ? editorPos : cur.bodyOffsetOfEditorPos(editorPos);
            }

            public void showBodyMatch(int s, int e) {
                showMatchInBody(s, e);
            }
        });
        tableEd = new TableEditor(() -> {
            annList.repaint();
            refresh();
        });
        cards = new java.awt.CardLayout();
        centerCards = new JPanel(cards);
        taScroll = new JScrollPane(ta);
        taScroll.addMouseWheelListener(this::wheelOnEditor);
        JPanel textCard = new JPanel(new BorderLayout());
        textCard.add(taScroll, BorderLayout.CENTER);
        textCard.add(buildViewBar(), BorderLayout.SOUTH);
        centerCards.add(textCard, "text");
        centerCards.add(tableEd, "table");
        java.awt.event.MouseAdapter pop = new java.awt.event.MouseAdapter() {
            @Override
            public void mousePressed(java.awt.event.MouseEvent e) {
                maybePopup(e);
            }

            @Override
            public void mouseReleased(java.awt.event.MouseEvent e) {
                maybePopup(e);
            }
        };
        ta.addMouseListener(pop);
        tableEd.table().addMouseListener(pop);
        JLabel tip = new JLabel("Select text (or table cells), then right-click for elements and edit actions");
        tip.setFont(tip.getFont().deriveFont(Font.ITALIC));
        tip.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));

        termBar = new TerminalBar(() -> {
            if (cur != null) loadStyle(cur);
            annList.repaint();
            refresh();
        });
        termBar.setVisible(false);
        termBar.showCodes.addActionListener(e -> reloadTerminalEditor());
        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.add(filterPanel);
        north.add(termBar);
        p.add(north, BorderLayout.NORTH);
        p.add(centerCards, BorderLayout.CENTER);
        JPanel south = new JPanel();
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        south.add(search);
        south.add(tip);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    private JPanel annTab() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        annList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean foc) {
                JLabel c = (JLabel) super.getListCellRendererComponent(l, v, i, sel, foc);
                Annotation a = (Annotation) v;
                if (cur != null && !cur.hasAnchor(a)) {
                    c.setText(c.getText() + "   (target not found - hidden)");
                    if (!sel) c.setForeground(Color.GRAY);
                }
                return c;
            }
        });
        JScrollPane sp = new JScrollPane(annList);
        sp.setPreferredSize(new Dimension(300, 90));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 1));
        bar.add(btn("Remove", "Remove the selected annotation", e -> removeAnn()));
        bar.add(btn("Reset position / size", "Undo manual moves and resizes made in the preview (the annotation snaps back to its text)", e -> resetAdjust()));
        bar.add(btn("Re-anchor to selection", "Attach the selected annotation to the text currently selected in the Content tab", e -> reanchor()));
        JPanel top = new JPanel(new BorderLayout());
        top.add(sp, BorderLayout.CENTER);
        top.add(bar, BorderLayout.SOUTH);

        aColor = new ColorButton(Color.RED, this::annChanged);
        aWidth = dspin(2, 0.5, 60, 0.5);
        aPad = ispin(3, 0, 60, 1);
        aFull = new JCheckBox("Stretch to full text width");
        aBlock = new JCheckBox("Gradient block arrow (off = simple line + head)");
        aAngle = dspin(90, -360, 360, 5);
        aLen = ispin(90, 5, 1500, 5);
        aHead = ispin(16, 4, 120, 1);
        aEdge = new JComboBox<>(Annotation.Edge.values());
        aDx = ispin(0, -1000, 1000, 2);
        aDy = ispin(0, -1000, 1000, 2);
        aStrength = ispin(8, 1, 80, 1);
        for (JSpinner s : new JSpinner[]{aWidth, aPad, aAngle, aLen, aHead, aDx, aDy, aStrength}) s.addChangeListener(e -> annChanged());
        aFull.addActionListener(e -> annChanged());
        aBlock.addActionListener(e -> annChanged());
        aEdge.addActionListener(e -> annChanged());

        Form f = new Form();
        f.row("Colour", wrapLeft(aColor));
        f.row("Line / stem width", aWidth);
        f.row("Padding around text", aPad);
        f.span(aFull);
        f.span(new JLabel("Arrow:"));
        f.span(aBlock);
        f.row("Angle (0 = right, 90 = down)", aAngle);
        f.row("Length", aLen);
        f.row("Head size", aHead);
        f.row("Start at edge of text", aEdge);
        f.row("Offset X / Y", twin(aDx, aDy));
        f.span(new JLabel("Pixelate / blur:"));
        f.row("Strength (cell size / radius)", aStrength);
        p.add(top, BorderLayout.NORTH);
        p.add(Ui.fast(new JScrollPane(f.top())), BorderLayout.CENTER);
        return p;
    }

    private JPanel styleTab() {
        showLabel = new JCheckBox("Show label");
        labelField = new JTextField(14);
        align = new JComboBox<>(new String[]{"Left", "Centre", "Right"});
        labelFont = new FontEditor(true, this::styleChanged);
        bodyFont = new FontEditor(true, this::styleChanged);
        highlight = new JCheckBox("Burp-style syntax colouring (request / response blocks)");
        bgOpt = new OptColor("Body background", new Color(240, 240, 240), this::styleChanged);
        beside = new JCheckBox("Place beside the previous block (same row) instead of below it");
        sepAfter = new JCheckBox("Separator line after this block");
        sepOpt = new OptColor("Custom separator colour", new Color(170, 170, 170), this::styleChanged);
        sepWidth = ispin(0, 0, 20, 1);
        wrapCols = ispin(100, 0, 500, 5);
        wrap = new JCheckBox("Wrap long lines (off = cut with ...)");
        maxLines = ispin(30, 0, 600, 1);
        imgMax = ispin(500, 40, 3000, 20);
        showLabel.addActionListener(e -> styleChanged());
        highlight.addActionListener(e -> styleChanged());
        beside.addActionListener(e -> styleChanged());
        sepAfter.addActionListener(e -> styleChanged());
        wrap.addActionListener(e -> styleChanged());
        align.addActionListener(e -> alignChosen());
        for (JSpinner s : new JSpinner[]{sepWidth, wrapCols, maxLines, imgMax}) s.addChangeListener(e -> styleChanged());
        labelField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) {
                styleChanged();
            }

            public void removeUpdate(DocumentEvent e) {
                styleChanged();
            }

            public void changedUpdate(DocumentEvent e) {
                styleChanged();
            }
        });
        borderEd = new BorderEditor(this::styleChanged);
        Form f = new Form();
        f.span(Txt.heading("Label", "(the red \"Request\" / \"Response\" header)"));
        f.row("", showLabel);
        f.row("Text", labelField);
        f.row("Alignment (label / block)", align);
        f.span(labelFont);
        f.span(Txt.heading("Body", null));
        f.span(bodyFont);
        f.span(highlight);
        f.span(bgOpt);
        f.span(Txt.heading("Fit", "(also see \"Max width\" in the preview toolbar)"));
        f.row("Wrap at columns (0 = off)", wrapCols);
        f.span(wrap);
        f.row("Max lines (0 = all)", maxLines);
        f.row("Image max width (px)", imgMax);
        f.span(Txt.heading("Border", "(around this layer; the whole capture has its own: Border tool in the palette)"));
        f.span(borderEd);
        f.span(Txt.heading("Layout", null));
        f.span(beside);
        f.span(sepAfter);
        f.span(sepOpt);
        f.row("Custom separator width (0 = global)", sepWidth);
        f.span(btn("Reset layer position and size", "Undo drag-moves and resizes of this layer made in the preview (it returns to its automatic place and size)", e -> resetLayer()));
        return new JPanel(new BorderLayout()) {{
            add(Ui.fast(new JScrollPane(f.top())));
        }};
    }

    private JPanel buildRight() {
        JPanel p = new JPanel(new BorderLayout());
        JPanel bar = new JPanel();
        bar.setLayout(new BoxLayout(bar, BoxLayout.Y_AXIS));
        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        JComboBox<String> zoom = new JComboBox<>(new String[]{"Fit width", "25%", "50%", "75%", "100%", "150%"});
        zoom.addActionListener(e -> {
            String s = (String) zoom.getSelectedItem();
            preview.setZoom(s.startsWith("Fit") ? 0 : Integer.parseInt(s.replace("%", "")) / 100.0);
        });
        scaleSpin = dspin(scale, 1, 4, 0.5);
        scaleSpin.addChangeListener(e -> {
            scale = ((Number) scaleSpin.getValue()).doubleValue();
            refresh();
        });
        widthSpin = ispin(maxWidth, 0, 5000, 50);
        widthSpin.setToolTipText(TIP_WIDTH);
        widthSpin.addChangeListener(e -> {
            maxWidth = ival(widthSpin);
            refresh();
        });
        heightSpin = ispin(maxHeight, 0, 20000, 50);
        heightSpin.setToolTipText(TIP_HEIGHT);
        heightSpin.addChangeListener(e -> {
            maxHeight = ival(heightSpin);
            refresh();
        });
        ratioBox = Ratio.box(ratio);
        ratioBox.addActionListener(e -> {
            double v = Ratio.value(ratioBox);
            if (v == ratio) return;
            ratio = v;
            lockSizeFields();
            refresh();
        });
        lockSizeFields();
        sideBox = new javax.swing.JCheckBox("Side by side", side);
        sideBox.setToolTipText("Put every layer in ONE row (request | response | ...) instead of stacking them. A capture is one or the other, never both.");
        sideBox.addActionListener(e -> {
            if (sideBox.isSelected() == side) return;
            side = sideBox.isSelected();
            refresh();
        });
        undoBtn = btn("\u21b6 Undo", "Undo (Ctrl/Cmd+Z)", e -> undo());
        redoBtn = btn("\u21b7 Redo", "Redo (Ctrl/Cmd+Y or Ctrl/Cmd+Shift+Z)", e -> redo());
        row1.add(undoBtn);
        row1.add(redoBtn);
        row1.add(btn("Preview window", "Open the preview in its own window (screenshot it with an external tool)", e -> openWindow()));
        row1.add(btn("Copy image", "Copy the PNG to the clipboard", e -> copy()));
        row1.add(btn("Save PNG...", "Save as PNG", e -> save()));
        row1.add(btn("Share...", "Upload the screenshot or the capture to a remote place (SFTP, FTP, S3, Google Cloud, Dropbox, Drive, HTTP API, network share...)", e -> share()));
        row2.add(new JLabel("Zoom"));
        row2.add(zoom);
        row2.add(new JLabel("Output scale \u00d7"));
        row2.add(scaleSpin);
        row2.add(new JLabel("Max width (px, 0 = off)"));
        row2.add(widthSpin);
        row2.add(new JLabel("Max height (px, 0 = off)"));
        row2.add(heightSpin);
        row2.add(new JLabel("Ratio (W:H)"));
        row2.add(ratioBox);
        row2.add(sideBox);
        bar.add(row1);
        bar.add(row2);
        bar.add(buildToolOptions());
        JPanel south = new JPanel(new BorderLayout());
        south.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        south.add(status);
        p.add(bar, BorderLayout.NORTH);
        p.add(new JScrollPane(preview), BorderLayout.CENTER);
        p.add(buildPalette(), BorderLayout.WEST);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    // ================================================================== tool palette (left of the preview)

    private PaintTool tool = PaintTool.SELECT;
    private ColorButton penColorBtn;
    private JSpinner penSizeSpin, penOpacitySpin, tolSpin;
    private JPanel optBar;
    private JLabel optHint;
    private final java.util.EnumMap<PaintTool, Integer> toolSize = new java.util.EnumMap<>(PaintTool.class);

    private JPanel buildToolOptions() {
        optBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        penColorBtn = new ColorButton(new Color(220, 30, 30), this::penChanged);
        penSizeSpin = ispin(4, 1, 200, 1);
        penOpacitySpin = ispin(100, 5, 100, 5);
        tolSpin = ispin(16, 0, 100, 2);
        penSizeSpin.addChangeListener(e -> penChanged());
        penOpacitySpin.addChangeListener(e -> penChanged());
        optHint = new JLabel(" ");
        optHint.setFont(optHint.getFont().deriveFont(Font.ITALIC));
        toolSize.put(PaintTool.PENCIL, 2);
        toolSize.put(PaintTool.BRUSH, 14);
        toolSize.put(PaintTool.ERASER, 18);
        updateToolOptions();
        return optBar;
    }

    private void updateToolOptions() {
        optBar.removeAll();
        boolean paint = tool == PaintTool.PENCIL || tool == PaintTool.BRUSH || tool == PaintTool.BUCKET;
        if (paint) {
            optBar.add(new JLabel("Colour"));
            optBar.add(penColorBtn);
        }
        if (tool == PaintTool.PENCIL || tool == PaintTool.BRUSH || tool == PaintTool.ERASER) {
            optBar.add(new JLabel("Size"));
            optBar.add(penSizeSpin);
        }
        if (tool == PaintTool.BRUSH) {
            optBar.add(new JLabel("Opacity %"));
            optBar.add(penOpacitySpin);
        }
        if (tool == PaintTool.BUCKET) {
            optBar.add(new JLabel("Tolerance"));
            optBar.add(tolSpin);
        }
        String h;
        switch (tool) {
            case SELECT: h = "Click an annotation or a whole layer to move / resize it. Arrow keys nudge."; break;
            case MARQUEE: h = "Drag a rectangle. Del erases it from the selected image layer, Enter crops the layer to it, Esc clears."; break;
            case PENCIL: h = "Freehand line on the Drawing layer."; break;
            case BRUSH: h = "Soft, semi-transparent stroke on the Drawing layer."; break;
            case BUCKET: h = "Fill the clicked area (looks at everything you see) on the Drawing layer."; break;
            default: h = "Erase parts of the Drawing layer.";
        }
        optHint.setText("  " + h);
        optBar.add(optHint);
        optBar.revalidate();
        optBar.repaint();
    }

    private void penChanged() {
        if (tool == PaintTool.PENCIL || tool == PaintTool.BRUSH || tool == PaintTool.ERASER) toolSize.put(tool, ival(penSizeSpin));
        preview.setPen(penColorBtn.get(), tool == PaintTool.BUCKET ? 1 : ival(penSizeSpin), tool == PaintTool.BRUSH ? ival(penOpacitySpin) / 100f : 1f);
    }

    private void setTool(PaintTool t) {
        tool = t;
        if (toolSize.containsKey(t)) penSizeSpin.setValue(toolSize.get(t));
        preview.setTool(t);
        penChanged();
        updateToolOptions();
    }

    private JPanel buildPalette() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 2));
        javax.swing.ButtonGroup g = new javax.swing.ButtonGroup();
        Object[][] tools = {
                {Icons.select(), "Select / move  -  click an annotation or a layer, drag to move, handles to resize", PaintTool.SELECT},
                {Icons.marquee(), "Rectangle selection  -  Del erases it from the selected image layer, Enter crops to it", PaintTool.MARQUEE},
                {Icons.pencil(), "Pencil  -  thin hard freehand line", PaintTool.PENCIL},
                {Icons.brush(), "Brush  -  soft semi-transparent stroke", PaintTool.BRUSH},
                {Icons.bucket(), "Bucket fill  -  fill the clicked area", PaintTool.BUCKET},
                {Icons.eraser(), "Eraser  -  erase parts of the Drawing layer", PaintTool.ERASER}};
        for (Object[] t : tools) {
            javax.swing.JToggleButton b = new javax.swing.JToggleButton((javax.swing.Icon) t[0], t[2] == PaintTool.SELECT);
            b.setToolTipText((String) t[1]);
            b.setFocusable(false);
            b.setMargin(new java.awt.Insets(5, 5, 5, 5));
            b.setMaximumSize(new Dimension(Short.MAX_VALUE, b.getPreferredSize().height));
            b.addActionListener(e -> setTool((PaintTool) t[2]));
            g.add(b);
            p.add(b);
        }
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(new javax.swing.JSeparator());
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(paletteBtn(Icons.box(), "Box  -  adds a red rectangle in the middle of the view; drag it into place", e -> addFree(Annotation.Type.BOX)));
        p.add(paletteBtn(Icons.arrow(), "Arrow  -  adds an arrow in the middle of the view; drag it into place", e -> addFree(Annotation.Type.ARROW)));
        p.add(paletteBtn(Icons.pixelate(), "Pixelate  -  adds a pixelate area; drag / resize it over what to hide", e -> addFree(Annotation.Type.PIXELATE)));
        JButton bord = paletteBtn(Icons.border(), "Border  -  colour, width, curvature and shadow for the selected layer or the whole screenshot", null);
        bord.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            m.add(item("Border of the selected layer...", "Colour, width, curvature and shadow around the layer selected in the Blocks list", x -> editLayerBorder()));
            m.add(item("Background and border of the whole capture...", "Remove the background or change its colour; colour, width, curvature and shadow around the entire screenshot", x -> editCaptureBorder()));
            m.show(bord, bord.getWidth(), 0);
        });
        p.add(bord);
        p.add(paletteBtn(Icons.blur(), "Blur  -  adds a blur area; drag / resize it over what to hide", e -> addFree(Annotation.Type.BLUR)));
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(new javax.swing.JSeparator());
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(paletteBtn(Icons.text(), "Text layer  -  custom header, footer or note", e -> addCustom()));
        JButton term = paletteBtn(Icons.terminal(), "Terminal layer  -  paste command output into a cmd / PowerShell / bash look-alike window", null);
        term.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            for (String name : Term.presets().keySet()) m.add(item(name, "Add a terminal in this colour scheme", x -> addTerminal(name)));
            m.show(term, term.getWidth(), 0);
        });
        p.add(term);
        JButton tbl = paletteBtn(Icons.table(), "Table layer  -  imitation of a Burp table (Intruder, Proxy history, ...), fully editable", null);
        tbl.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            for (String name : Templates.all().keySet()) m.add(item(name, "Add this table as a new layer", x -> addTable(name)));
            m.show(tbl, tbl.getWidth(), 0);
        });
        p.add(tbl);
        JButton img = paletteBtn(Icons.picture(), "Image layer  -  from a file, the clipboard, rendered HTML or a screen region", null);
        img.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            m.add(item("From file...", "Add an image file as a layer", x -> addImageFromFile()));
            m.add(item("From clipboard", "Add the image on the clipboard as a layer", x -> addImageFromClipboard()));
            m.addSeparator();
            m.add(item("Render HTML...", "Render HTML (selection, response body or pasted) and pick a region", x -> renderHtmlAction()));
            m.add(item("Capture screen region...", "Grab the screen after a delay and pick a region", x -> screenAction()));
            m.show(img, img.getWidth(), 0);
        });
        p.add(img);
        p.add(paletteBtn(Icons.pick(), "Pick from Burp  -  point at any button, text or table in Burp and turn it into an editable layer", e -> pickFromBurp()));
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(new javax.swing.JSeparator());
        p.add(javax.swing.Box.createVerticalStrut(6));
        p.add(paletteBtn(Icons.crop(), "Crop / cut out parts of the selected layer", e -> cropLayer()));
        p.add(javax.swing.Box.createVerticalGlue());
        return p;
    }

    private void editCaptureBorder() {
        BorderEditor.edit(this, "Capture background and border", frame, f -> {
            frame = f;
            refresh();
        });
    }

    private void editLayerBorder() {
        final Block target = cur;
        if (target == null) {
            JOptionPane.showMessageDialog(this, "Select a layer in the Blocks list first.");
            return;
        }
        BorderEditor.edit(this, "Border of \"" + target.label + "\"", target.border, f -> {
            target.border = f;
            loading = true;
            borderEd.load(f);
            loading = false;
            list.repaint();
            refresh();
        });
    }

    private JButton paletteBtn(javax.swing.Icon icon, String tip, java.awt.event.ActionListener l) {
        JButton b = iconBtn(icon, tip, l == null ? e -> { } : l);
        b.setMargin(new java.awt.Insets(5, 5, 5, 5));
        b.setMaximumSize(new Dimension(Short.MAX_VALUE, b.getPreferredSize().height));
        return b;
    }

    // ================================================================== drawing layer (pencil / brush / bucket / eraser)

    private static BufferedImage copyArgb(BufferedImage src) {
        BufferedImage o = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = o.createGraphics();
        g.drawImage(src, 0, 0, null);
        g.dispose();
        return o;
    }

    private Block drawingLayer(boolean create) {
        for (Block b : blocks()) if (b.overlay) return b;
        if (!create || last == null) return null;
        BufferedImage im = new BufferedImage(last.getWidth(), last.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Block b = Block.drawing(im, last.getWidth() / scale);
        model.addElement(b);
        return b;
    }

    /** The drawing image grows with the canvas so strokes can reach everywhere. */
    private void ensureDrawingCovers(Block d) {
        double ppx = d.image.getWidth() / d.imageW;
        double needW = last.getWidth() / scale - d.offX, needH = last.getHeight() / scale - d.offY;
        double haveW = d.imageW, haveH = d.image.getHeight() / ppx;
        if (needW <= haveW + 0.5 && needH <= haveH + 0.5) return;
        double nw = Math.max(needW, haveW), nh = Math.max(needH, haveH);
        BufferedImage n = new BufferedImage((int) Math.ceil(nw * ppx), (int) Math.ceil(nh * ppx), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = n.createGraphics();
        g.drawImage(d.image, 0, 0, null);
        g.dispose();
        d.image = n;
        d.imageW = n.getWidth() / ppx;
    }

    private void paintStroke(PaintTool t, java.util.List<java.awt.geom.Point2D> pts) {
        if (pts.isEmpty() || last == null) return;
        Block d = drawingLayer(t != PaintTool.ERASER);
        if (d == null) {
            status.setText("Nothing to erase - the Drawing layer is empty.");
            return;
        }
        ensureDrawingCovers(d);
        double ppx = d.image.getWidth() / d.imageW;
        BufferedImage ni = copyArgb(d.image);
        java.awt.Graphics2D g = ni.createGraphics();
        boolean hard = t == PaintTool.PENCIL;
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, hard ? java.awt.RenderingHints.VALUE_ANTIALIAS_OFF : java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        float w = (float) Math.max(1.0, ival(penSizeSpin) * ppx);
        if (t == PaintTool.ERASER) g.setComposite(java.awt.AlphaComposite.Clear);
        else g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, t == PaintTool.BRUSH ? ival(penOpacitySpin) / 100f : 1f));
        g.setColor(penColorBtn.get());
        g.setStroke(new java.awt.BasicStroke(w, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
        java.awt.geom.Path2D.Double path = new java.awt.geom.Path2D.Double();
        for (int i = 0; i < pts.size(); i++) {
            double x = (pts.get(i).getX() - d.offX) * ppx, y = (pts.get(i).getY() - d.offY) * ppx;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        if (pts.size() == 1) g.fill(new java.awt.geom.Ellipse2D.Double((pts.get(0).getX() - d.offX) * ppx - w / 2, (pts.get(0).getY() - d.offY) * ppx - w / 2, w, w));
        else g.draw(path);
        g.dispose();
        d.image = ni;
        renderNow();
        onChanged.run();
    }

    private void bucketFill(double x1x, double y1x) {
        if (last == null) return;
        int W = last.getWidth(), H = last.getHeight();
        int sx = Math.max(0, Math.min(W - 1, (int) Math.round(x1x * scale))), sy = Math.max(0, Math.min(H - 1, (int) Math.round(y1x * scale)));
        int[] px = last.getRGB(0, 0, W, H, null, 0, W);
        int seed = px[sy * W + sx];
        double max = ival(tolSpin) / 100.0 * 441.67;
        boolean[] mask = new boolean[W * H];
        int[] queue = new int[W * H];
        int qh = 0, qt = 0;
        queue[qt++] = sy * W + sx;
        mask[sy * W + sx] = true;
        int sr = (seed >> 16) & 255, sg = (seed >> 8) & 255, sb = seed & 255;
        while (qh < qt) {
            int cur = queue[qh++], cx = cur % W, cy = cur / W;
            int[] nb = {cx > 0 ? cur - 1 : -1, cx < W - 1 ? cur + 1 : -1, cy > 0 ? cur - W : -1, cy < H - 1 ? cur + W : -1};
            for (int n : nb) {
                if (n < 0 || mask[n]) continue;
                int c = px[n];
                int dr = ((c >> 16) & 255) - sr, dg = ((c >> 8) & 255) - sg, db = (c & 255) - sb;
                if (Math.sqrt(dr * dr + dg * dg + db * db) <= max) {
                    mask[n] = true;
                    queue[qt++] = n;
                }
            }
        }
        // grow by one pixel so anti-aliased edges are covered too
        boolean[] grown = mask.clone();
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            if (!mask[y * W + x]) continue;
            if (x > 0) grown[y * W + x - 1] = true;
            if (x < W - 1) grown[y * W + x + 1] = true;
            if (y > 0) grown[(y - 1) * W + x] = true;
            if (y < H - 1) grown[(y + 1) * W + x] = true;
        }
        int col = penColorBtn.get().getRGB() | 0xff000000;
        BufferedImage m = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        int[] mp = new int[W * H];
        for (int i = 0; i < mp.length; i++) mp[i] = grown[i] ? col : 0;
        m.setRGB(0, 0, W, H, mp, 0, W);
        Block d = drawingLayer(true);
        ensureDrawingCovers(d);
        double ppx = d.image.getWidth() / d.imageW;
        BufferedImage ni = copyArgb(d.image);
        java.awt.Graphics2D g = ni.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        java.awt.geom.AffineTransform at = new java.awt.geom.AffineTransform();
        at.translate(-d.offX * ppx, -d.offY * ppx);
        at.scale(ppx / scale, ppx / scale);
        g.drawImage(m, at, null);
        g.dispose();
        d.image = ni;
        renderNow();
        onChanged.run();
    }

    // ================================================================== selection: erase / crop

    private Renderer.Layer layerOfBlock(Block b) {
        if (lastRes == null) return null;
        for (Renderer.Layer l : lastRes.layers) if (l.block == b) return l;
        return null;
    }

    /** The image layer the selection tools act on, or null (with a hint) if the selected layer is not an image. */
    private Block imageTarget() {
        if (cur != null && cur.kind == Block.Kind.IMAGE && cur.image != null) return cur;
        status.setText("Select an image layer (or the Drawing layer) first. Text layers can be converted with Crop / cut out (it offers to turn them into an image).");
        return null;
    }

    private void eraseRegion(Rectangle dev) {
        Block b = imageTarget();
        Renderer.Layer l = b == null ? null : layerOfBlock(b);
        if (l == null) return;
        Rectangle r = dev.intersection(l.body);
        if (r.isEmpty()) {
            status.setText("The selection does not touch the selected layer.");
            return;
        }
        double kx = b.image.getWidth() / (double) l.body.width, ky = b.image.getHeight() / (double) l.body.height;
        BufferedImage ni = copyArgb(b.image);
        java.awt.Graphics2D g = ni.createGraphics();
        g.setComposite(java.awt.AlphaComposite.Clear);
        g.fillRect((int) Math.floor((r.x - l.body.x) * kx), (int) Math.floor((r.y - l.body.y) * ky), (int) Math.ceil(r.width * kx) + 1, (int) Math.ceil(r.height * ky) + 1);
        g.dispose();
        b.image = ni;
        commitHistory();
        renderNow();
        commitHistory();
        onChanged.run();
        status.setText("Erased the selected area from the layer.");
    }

    private void cropRegion(Rectangle dev) {
        Block b = imageTarget();
        Renderer.Layer l = b == null ? null : layerOfBlock(b);
        if (l == null) return;
        if (b.overlay) {
            status.setText("The Drawing layer cannot be cropped - use Del to erase parts of it.");
            return;
        }
        Rectangle r = dev.intersection(l.body);
        if (r.width < 3 || r.height < 3) {
            status.setText("The selection does not touch the selected layer.");
            return;
        }
        double kx = b.image.getWidth() / (double) l.body.width, ky = b.image.getHeight() / (double) l.body.height;
        int ix = (int) Math.floor((r.x - l.body.x) * kx), iy = (int) Math.floor((r.y - l.body.y) * ky);
        int iw = Math.min(b.image.getWidth() - ix, (int) Math.ceil(r.width * kx)), ih = Math.min(b.image.getHeight() - iy, (int) Math.ceil(r.height * ky));
        BufferedImage ni = new BufferedImage(Math.max(1, iw), Math.max(1, ih), BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = ni.createGraphics();
        g.drawImage(b.image, -ix, -iy, null);
        g.dispose();
        commitHistory();
        b.offX += (r.x - l.body.x) / scale;
        b.offY += (r.y - l.body.y) / scale;
        b.imageW = r.width / scale;
        b.image = ni;
        renderNow();
        commitHistory();
        preview.clearMarquee();
        onChanged.run();
        status.setText("Cropped the layer to the selection.");
    }

    /** A pixel image of one layer on its own (labels and its own annotations included, no outer margin). */
    private BufferedImage rasterize(Block b) {
        Block t = b.duplicate();
        t.beside = false;
        t.separatorAfter = false;
        t.offX = t.offY = 0;
        t.annotations.removeIf(a -> a.free);
        BufferedImage im = Renderer.render(java.util.Collections.singletonList(t), st, scale, maxWidth);
        int m = (int) Math.round(st.margin * scale);
        int w = Math.max(1, im.getWidth() - 2 * m), h = Math.max(1, im.getHeight() - 2 * m);
        BufferedImage o = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = o.createGraphics();
        g.drawImage(im, -m, -m, null);
        g.dispose();
        return o;
    }

    /** Crop button: opens the crop / cut-out dialog for the selected layer. */
    private void cropLayer() {
        if (cur == null) {
            status.setText("Select a layer first.");
            return;
        }
        java.awt.Window w = Ui.window(this);
        if (cur.kind == Block.Kind.IMAGE && cur.image != null) {
            Renderer.Layer l = layerOfBlock(cur);
            double disp1x = l == null ? cur.image.getWidth() / scale : l.body.width / scale;
            ImagePicker.Edited ed = ImagePicker.edit(w, "Crop / cut out - " + cur.label, cur.image);
            if (ed == null) return;
            commitHistory();
            double k = disp1x / cur.image.getWidth();
            cur.offX += ed.dx * k;
            cur.offY += ed.dy * k;
            cur.imageW = ed.img.getWidth() * k;
            cur.image = ed.img;
            renderNow();
            commitHistory();
            onChanged.run();
            return;
        }
        int choice = JOptionPane.showOptionDialog(w, "This layer is text, so cropping turns it into an image\n(the text can no longer be edited afterwards).",
                "Crop layer", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                new Object[]{"Replace the layer", "Add as a new image layer", "Cancel"}, "Add as a new image layer");
        if (choice != 0 && choice != 1) return;
        BufferedImage ras = rasterize(cur);
        ImagePicker.Edited ed = ImagePicker.edit(w, "Crop / cut out - " + cur.label, ras);
        BufferedImage fin = ed == null ? null : ed.img;
        if (fin == null) return;
        commitHistory();
        Block nb = Block.image(fin);
        nb.imageW = fin.getWidth() / scale;
        nb.offX = cur.offX + ed.dx / scale;
        nb.offY = cur.offY + ed.dy / scale;
        nb.label = cur.label;
        int at = model.indexOf(cur);
        if (choice == 0) {
            nb.beside = cur.beside;
            nb.separatorAfter = cur.separatorAfter;
            model.set(at, nb);
        } else {
            model.add(at + 1, nb);
        }
        list.setSelectedValue(nb, true);
        renderNow();
        commitHistory();
        onChanged.run();
    }

    // ================================================================== pick from Burp

    private void pickFromBurp() {
        status.setText("Click any element in Burp to pick it. Ctrl+click = use the UI (switch tabs, open menus), mouse wheel = parent / child, Esc = cancel.");
        UiPicker.pick(c -> {
            UiPicker.Picked pk = UiPicker.inspect(c);
            java.util.List<String> opts = new ArrayList<>();
            if (pk.table != null) opts.add("Editable table");
            if (pk.text != null) opts.add("Editable text");
            opts.add("Image snapshot");
            opts.add("Cancel");
            String desc = c.getClass().getSimpleName() + " (" + c.getWidth() + " x " + c.getHeight() + ")";
            int ch = JOptionPane.showOptionDialog(Ui.window(this), "Picked: " + desc + "\nAdd it as:", "Pick from Burp",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts.toArray(), opts.get(0));
            if (ch < 0 || ch >= opts.size()) return;
            String o = opts.get(ch);
            if (o.equals("Editable table")) {
                Block b = Block.table("Picked table", pk.table, st);
                b.bodyFont = new FontSpec("Segoe UI", Math.max(10, pk.fontSize), false, false, new Color(20, 20, 20));
                insert(b);
                status.setText("Added the picked table (" + (pk.table.size() - 1) + " rows) - edit it in the Content tab.");
            } else if (o.equals("Editable text")) {
                Block b = Block.custom("Picked text", st);
                b.showLabel = false;
                b.text = pk.text;
                insert(b);
            } else if (o.equals("Image snapshot")) {
                BufferedImage im = UiPicker.snapshot(c);
                Block b = Block.image(im);
                b.imageW = c.getWidth();
                b.label = "Picked " + c.getClass().getSimpleName();
                insert(b);
                status.setText("Added a snapshot of the picked element (" + im.getWidth() + " x " + im.getHeight() + " px).");
            }
        }, () -> status.setText("Pick cancelled."));
    }

    // ================================================================== undo / redo

    private Snap snap() {
        Snap s = new Snap();
        for (Block b : blocks()) {
            Block d = b.duplicate();
            d.genText = null; // a second full copy of the text per undo step; it is recomputed when the layer is opened
            s.blocks.add(d);
        }
        s.scale = scale;
        s.maxWidth = maxWidth;
        s.maxHeight = maxHeight;
        s.ratio = ratio;
        s.side = side;
        s.frame = frame == null ? null : frame.copy();
        s.sel = list.getSelectedIndex();
        s.sig = Store.signature(scale, maxWidth, maxHeight, ratio, side, frame, blocks());
        return s;
    }

    /** Size of the distinct texts held by the undo steps (steps that did not change a text share the same string). */
    private long historyBytes() {
        java.util.Map<String, Boolean> seen = new java.util.IdentityHashMap<>();
        long total = 0;
        for (Snap sn : undo) {
            for (Block b : sn.blocks) {
                if (seen.put(b.text, Boolean.TRUE) == null) total += b.text.length();
                if (seen.put(b.raw, Boolean.TRUE) == null) total += b.raw.length();
            }
        }
        return total;
    }

    /** Pushes the state before the latest batch of edits onto the undo stack (no-op if nothing changed). */
    private void commitHistory() {
        histTimer.stop();
        if (committed == null) {
            committed = snap();
            return;
        }
        if (Store.signature(scale, maxWidth, maxHeight, ratio, side, frame, blocks()).equals(committed.sig)) return;
        undo.push(committed);
        // at most 100 steps, and at most ~200 MB of text in them (every step of a multi-megabyte body is a full copy of it)
        while (undo.size() > 100 || (undo.size() > 1 && historyBytes() > (200L << 20))) undo.removeLast();
        redo.clear();
        committed = snap();
        updateUndoButtons();
    }

    private void undo() {
        commitHistory();
        if (undo.isEmpty()) return;
        redo.push(committed);
        committed = undo.pop();
        applySnap(committed);
    }

    private void redo() {
        commitHistory();
        if (redo.isEmpty()) return;
        undo.push(committed);
        committed = redo.pop();
        applySnap(committed);
    }

    private void applySnap(Snap s) {
        histTimer.stop();
        scale = s.scale;
        maxWidth = s.maxWidth;
        maxHeight = s.maxHeight;
        ratio = s.ratio;
        side = s.side;
        frame = s.frame == null ? null : s.frame.copy();
        scaleSpin.setValue(scale);
        widthSpin.setValue(maxWidth);
        heightSpin.setValue(maxHeight);
        ratioBox.setSelectedItem(Ratio.format(ratio));
        sideBox.setSelected(side);
        lockSizeFields();
        model.clear();
        for (Block b : s.blocks) model.addElement(b.duplicate()); // history entries stay immutable
        int i = Math.min(s.sel, model.size() - 1);
        if (i >= 0) list.setSelectedIndex(i);
        else {
            cur = null;
            refresh();
        }
        renderNow();
        updateUndoButtons();
        onChanged.run();
    }

    private void updateUndoButtons() {
        if (undoBtn != null) undoBtn.setEnabled(!undo.isEmpty());
        if (redoBtn != null) redoBtn.setEnabled(!redo.isEmpty());
    }

    private void installUndoKeys() {
        int mask;
        try {
            mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (java.awt.HeadlessException e) {
            mask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
        javax.swing.InputMap im = getInputMap(WHEN_IN_FOCUSED_WINDOW);
        javax.swing.ActionMap am = getActionMap();
        im.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_Z, mask), "pt-undo");
        im.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_Z, mask | java.awt.event.InputEvent.SHIFT_DOWN_MASK), "pt-redo");
        im.put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_Y, mask), "pt-redo");
        am.put("pt-undo", new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                undo();
            }
        });
        am.put("pt-redo", new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                redo();
            }
        });
    }

    // ================================================================== editing in the preview

    private Block ownerOf(Annotation a) {
        for (Block b : blocks()) if (b.annotations.contains(a)) return b;
        return null;
    }

    private void pickAnnotation(Annotation a) {
        if (a == null) {
            annList.clearSelection();
            return;
        }
        Block b = ownerOf(a);
        if (b == null) return;
        if (b != cur) list.setSelectedValue(b, true);
        annList.setSelectedValue(a, true);
        tabs.setSelectedIndex(1);
    }

    private void deleteAnnotation(Annotation a) {
        Block b = ownerOf(a);
        if (b == null) return;
        commitHistory();
        b.annotations.remove(a);
        annModel.removeElement(a);
        renderNow();
        commitHistory();
        onChanged.run();
    }

    // ================================================================== helpers

    private static JButton iconBtn(javax.swing.Icon icon, String tip, java.awt.event.ActionListener l) {
        JButton b = new JButton(icon);
        b.setToolTipText(tip);
        b.setMargin(new java.awt.Insets(6, 10, 6, 10));
        b.setFocusable(false);
        b.addActionListener(l);
        return b;
    }

    private static JMenuItem item(String text, String tip, java.awt.event.ActionListener l) {
        JMenuItem m = new JMenuItem(text);
        m.setToolTipText(tip);
        m.addActionListener(l);
        return m;
    }

    /** A button that pops up a menu; a null entry is a separator. */
    private static JButton menuBtn(String text, javax.swing.Icon icon, String tip, JMenuItem... items) {
        JButton b = new JButton(text + " ▾", icon);
        b.setToolTipText(tip);
        b.setMargin(new java.awt.Insets(6, 10, 6, 10));
        b.setFocusable(false);
        b.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            for (JMenuItem i : items) {
                if (i == null) m.addSeparator();
                else m.add(i);
            }
            m.show(b, 0, b.getHeight());
        });
        return b;
    }

    /** One-line description of what the current filters hide. */
    private void updateSummary() {
        if (filterSummary == null || cur == null || !cur.isHttp()) return;
        List<String> s = new ArrayList<>();
        if (!cur.incFirst) s.add("no first line");
        if (!cur.incHeaders) s.add("no headers");
        else if (!cur.hiddenHeaders.isEmpty()) s.add(cur.hiddenHeaders.size() + " header" + (cur.hiddenHeaders.size() == 1 ? "" : "s") + " hidden");
        if (!cur.incBody) s.add("no body");
        else {
            if (!cur.hiddenParams.isEmpty()) s.add(cur.hiddenParams.size() + " param" + (cur.hiddenParams.size() == 1 ? "" : "s") + " hidden");
            if (cur.maxBodyChars > 0) s.add("body cut at " + cur.maxBodyChars);
        }
        filterSummary.setText(s.isEmpty() ? "everything shown" : String.join(", ", s));
    }

    private static JButton btn(String text, String tip, java.awt.event.ActionListener l) {
        JButton b = new JButton(text);
        b.setToolTipText(tip);
        b.setMargin(new java.awt.Insets(2, 6, 2, 6));
        b.setFocusable(false); // keeps the text selection / focus in the editor
        if (l != null) b.addActionListener(l);
        return b;
    }

    private static JSpinner ispin(int v, int min, int max, int step) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, step));
    }

    private static JSpinner dspin(double v, double min, double max, double step) {
        return new JSpinner(new SpinnerNumberModel(v, min, max, step));
    }

    private static JPanel wrapLeft(Component c) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.add(c);
        return p;
    }

    private static JPanel twin(Component a, Component b) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        p.add(a);
        p.add(b);
        return p;
    }

    private static int ival(JSpinner s) {
        return ((Number) s.getValue()).intValue();
    }

    private static double dval(JSpinner s) {
        return ((Number) s.getValue()).doubleValue();
    }

    double scale() {
        return scale;
    }

    int maxWidth() {
        return maxWidth;
    }

    /** Border around the whole capture (null = none). */
    Border frame() {
        return frame == null ? null : frame.copy();
    }

    /** Sets the capture border when a saved capture is opened (not an edit: nothing is marked as changed). */
    int maxHeight() {
        return maxHeight;
    }

    /** For a capture that was just created or loaded: sets the limit without making an undo step of its own. */
    void setMaxHeight(int h) {
        maxHeight = Math.max(0, Math.min(20000, h));
        heightSpin.setValue(maxHeight);
        maxHeight = ival(heightSpin);
    }

    double ratio() {
        return ratio;
    }

    boolean side() {
        return side;
    }

    /** For a capture that was just created or loaded: sets the layout without making an undo step of its own. */
    void setSide(boolean v) {
        side = v;
        sideBox.setSelected(v);
    }

    void agentSetSide(boolean v) {
        setSide(v);
    }

    /** For a capture that was just created or loaded: sets the ratio without making an undo step of its own. */
    void setRatio(double r) {
        ratio = Ratio.clamp(r);
        ratioBox.setSelectedItem(Ratio.format(ratio));
        ratio = Ratio.value(ratioBox);
        lockSizeFields();
    }

    private static final String TIP_WIDTH = "Maximum screenshot width in pixels (at 1x). Text wraps and images shrink to fit. 0 = unlimited.",
            TIP_HEIGHT = "Maximum screenshot height in pixels (at 1x). Long text is trimmed to \"...\" (boxed lines are kept), then images shrink. 0 = unlimited.",
            TIP_LOCKED = " Locked while a ratio is set: the ratio decides the shape. Set the ratio to Off to use it.";

    /** Max width and Max height do not apply while a ratio is set: grey them out. */
    private void lockSizeFields() {
        boolean free = ratio <= 0;
        if (widthSpin != null) {
            widthSpin.setEnabled(free);
            widthSpin.setToolTipText(free ? TIP_WIDTH : TIP_WIDTH + TIP_LOCKED);
        }
        if (heightSpin != null) {
            heightSpin.setEnabled(free);
            heightSpin.setToolTipText(free ? TIP_HEIGHT : TIP_HEIGHT + TIP_LOCKED);
        }
    }

    Persist.Snap persistSnap(String title) {
        Persist.Snap s = new Persist.Snap(captureId, title, scale, maxWidth, frame, blocks());
        s.maxHeight = maxHeight;
        s.ratio = ratio;
        s.side = side;
        return s;
    }

    void setFrame(Border f) {
        frame = f == null || f.isNone() ? null : f.copy();
        renderNow();
    }

    List<Block> blocks() {
        List<Block> l = new ArrayList<>();
        for (int i = 0; i < model.size(); i++) l.add(model.get(i));
        return l;
    }

    // ================================================================== block management

    private void select(Block b) {
        cur = b;
        preview.followBlock(b);
        loading = true;
        try {
            if (b != null) {
                boolean http = b.isHttp(), img = b.kind == Block.Kind.IMAGE;
                filterPanel.setVisible(http);
                termBar.setVisible(b.kind == Block.Kind.TERMINAL);
                if (b.kind == Block.Kind.TERMINAL) termBar.load(b);
                ta.setEnabled(!img);
                boolean tbl = b.kind == Block.Kind.TABLE;
                cards.show(centerCards, tbl ? "table" : "text");
                search.setVisible(!img && !tbl);
                if (tbl) tableEd.load(b);
                if (b.isHttp() && b.genText == null) b.genText = b.generate(); // base for merging later filter changes with manual edits
                ta.setText(img ? "(image block - no text)" : b.kind == Block.Kind.TERMINAL ? termText(b) : b.editorText());
                ta.setCaretPosition(0);
                incFirst.setSelected(b.incFirst);
                incHeaders.setSelected(b.incHeaders);
                incBody.setSelected(b.incBody);
                (b.pretty ? viewPretty : viewRaw).setSelected(true);
                maxBody.setValue(b.maxBodyChars);
                if (http) {
                    List<String> hl = b.headLines();
                    hdrList.set(hl.subList(Math.min(1, hl.size()), hl.size()), 1, b.hiddenHeaders, this::filtersChanged);
                    List<String> ps = b.formParams();
                    parList.set(ps == null ? new ArrayList<>() : ps, 0, b.hiddenParams, this::filtersChanged);
                }
                loadStyle(b);
                updateSummary();
                annModel.clear();
                for (Annotation a : b.annotations) annModel.addElement(a);
                annList.clearSelection();
            }
        } finally {
            loading = false;
        }
        updateViewBar();
        loadAnn();
        refresh();
    }

    private void loadStyle(Block b) {
        boolean was = loading;
        loading = true;
        showLabel.setSelected(b.showLabel);
        labelField.setText(b.label);
        align.setSelectedIndex(b.align);
        labelFont.load(b.labelFont, st.labelFont);
        bodyFont.load(b.bodyFont, st.bodyFont);
        highlight.setSelected(b.highlight);
        bgOpt.set(b.background);
        beside.setSelected(b.beside);
        beside.setEnabled(model.indexOf(b) > 0);
        sepAfter.setSelected(b.separatorAfter);
        sepOpt.set(b.sepColor);
        sepWidth.setValue(b.sepWidth);
        borderEd.load(b.border);
        wrapCols.setValue(b.wrapCols);
        wrap.setSelected(b.wrap);
        maxLines.setValue(b.maxLines);
        imgMax.setValue(b.imageMaxWidth);
        boolean img = b.kind == Block.Kind.IMAGE;
        bodyFont.setEnabled(!img);
        wrapCols.setEnabled(!img);
        maxLines.setEnabled(!img);
        imgMax.setEnabled(img);
        loading = was;
    }

    /** Left / Centre / Right are positions on the whole canvas: choosing one first drops any manual horizontal move. */
    private void alignChosen() {
        if (loading || cur == null) return;
        commitHistory();
        cur.align = align.getSelectedIndex();
        cur.offX = 0;
        styleChanged();
    }

    private void styleChanged() {
        if (loading || cur == null) return;
        cur.showLabel = showLabel.isSelected();
        cur.label = labelField.getText();
        cur.align = align.getSelectedIndex();
        cur.labelFont = labelFont.value();
        cur.bodyFont = bodyFont.value();
        cur.highlight = highlight.isSelected();
        cur.background = bgOpt.get();
        cur.beside = beside.isSelected() && model.indexOf(cur) > 0;
        cur.separatorAfter = sepAfter.isSelected();
        cur.sepColor = sepOpt.get();
        cur.sepWidth = ival(sepWidth);
        cur.border = borderEd.value();
        cur.wrapCols = ival(wrapCols);
        cur.wrap = wrap.isSelected();
        cur.maxLines = ival(maxLines);
        cur.imageMaxWidth = ival(imgMax);
        list.repaint();
        refresh();
    }

    /** Shows the current editor text of the layer (the slice, for a long body) and refreshes everything that depends on it. */
    private void refreshEditor(int caret) {
        loading = true;
        ta.setText(cur.editorText());
        ta.setCaretPosition(Math.max(0, Math.min(caret, ta.getDocument().getLength())));
        loading = false;
        annList.repaint();
        updateSummary();
        updateViewBar();
        refresh();
    }

    /**
     * Pretty / Raw: re-formats only the body of the text as it is now, so manual edits (deleted headers, removed lines,
     * collapsed parts) survive the switch.
     */
    private void viewChanged() {
        if (loading || cur == null || !cur.isHttp()) return;
        boolean toPretty = viewPretty.isSelected();
        if (toPretty == cur.pretty) return;
        cur.pretty = toPretty;
        String ct = cur.headerValue("content-type");
        String[] hb = Block.splitBody(cur.text);
        String body = hb[1];
        int oldLen = Math.max(1, body.length());
        if (!body.trim().isEmpty()) body = toPretty ? Pretty.format(body, ct) : Pretty.compact(body, ct);
        String text = hb[0].isEmpty() ? body : body.isEmpty() ? hb[0] : hb[0] + "\n\n" + body;
        cur.viewOffset = (int) ((long) cur.viewOffset * Math.max(1, body.length()) / oldLen); // keep the same relative position
        cur.setFullText(text);
        cur.genText = cur.generate();
        refreshEditor(0);
    }

    /** A filter changed: the new filtered text is merged with the user's manual edits (the edits win where both touch the same lines). */
    private void filtersChanged() {
        if (loading || cur == null || !cur.isHttp()) return;
        final Block b = cur;
        String base = b.genText;
        b.incFirst = incFirst.isSelected();
        b.incHeaders = incHeaders.isSelected();
        b.incBody = incBody.isSelected();
        b.pretty = viewPretty.isSelected();
        b.maxBodyChars = ival(maxBody);
        String generated = b.generate();
        int caret = ta.getCaretPosition();
        String merged = generated;
        String note = null;
        if (base != null && !b.text.equals(generated)) {
            Merge3.Result r = Merge3.merge(base, b.text, generated);
            if (r == null) {
                Object[] opts = {"Discard my edits and apply the filter", "Keep my edits"};
                int ch = JOptionPane.showOptionDialog(Ui.window(this), "Your edits are too extensive to be combined with this filter change automatically.",
                        "Filters", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, opts, opts[1]);
                if (ch != 0) merged = b.text;
                else caret = 0;
            } else {
                merged = r.text;
                if (!merged.equals(generated)) note = r.conflicts > 0
                        ? "Filter applied; your manual edits were kept (" + r.conflicts + " filter change" + (r.conflicts == 1 ? "" : "s") + " skipped where they touched the same lines)."
                        : "Filter applied on top of your manual edits.";
            }
        }
        b.setFullText(merged);
        b.genText = generated;
        refreshEditor(caret);
        if (note != null) status.setText(note);
    }

    /** Discards manual edits and rebuilds the text from the captured message with the current filters. */
    private void resetText() {
        if (cur == null || !cur.isHttp()) return;
        String generated = cur.generate();
        if (!cur.text.equals(generated)
                && JOptionPane.showConfirmDialog(Ui.window(this), "Discard your manual edits of this layer's text?", "Reset text", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        cur.setFullText(generated);
        cur.genText = generated;
        refreshEditor(0);
    }

    // ------------------------------------------------------------------ window over a long body

    private JPanel buildViewBar() {
        viewBar = new JPanel(new BorderLayout(6, 2));
        viewBar.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
        viewInfo = new JLabel(" ");
        viewScroll = new javax.swing.JScrollBar(javax.swing.JScrollBar.HORIZONTAL, 0, 1, 0, 1);
        viewScroll.addAdjustmentListener(e -> {
            if (!viewAdjusting && !loading && cur != null && cur.windowed()) moveWindow(viewScroll.getValue(), 0);
        });
        viewSizeSpin = ispin(10000, 10, Block.MAX_WINDOW_CHARS, 1000);
        viewSizeSpin.setToolTipText("How much is shown at a time. The window keeps this size while you scroll.");
        viewSizeSpin.addChangeListener(e -> {
            if (viewAdjusting || cur == null || !cur.isHttp()) return;
            cur.viewSize = ival(viewSizeSpin);
            cur.viewOn = cur.windowed() || cur.viewOn == 1 ? 1 : cur.viewOn;
            cur.invalidateWindow();
            refreshEditor(0);
        });
        viewUnitBox = new javax.swing.JComboBox<>(new String[]{"characters", "lines"});
        viewUnitBox.addActionListener(e -> {
            if (viewAdjusting || cur == null || !cur.isHttp()) return;
            cur.viewUnit = viewUnitBox.getSelectedIndex();
            cur.viewSize = cur.viewUnit == 0 ? 10000 : 100;
            cur.viewOn = 1;
            cur.invalidateWindow();
            refreshEditor(0);
        });
        viewGoto = new JTextField(8);
        viewGoto.setToolTipText("Jump to a character offset (or a line number when the unit is lines) and press Enter");
        viewGoto.addActionListener(e -> {
            if (cur == null || !cur.isHttp()) return;
            try {
                int v = Integer.parseInt(viewGoto.getText().trim().replace(",", "").replace(" ", ""));
                int off = cur.viewUnit == 1 ? cur.lineStartOffset(Math.max(1, v)) : v;
                if (off < 0) status.setText("The body has fewer than " + v + " lines.");
                else moveWindow(off, 0);
            } catch (NumberFormatException ex) {
                status.setText("Enter a number.");
            }
        });
        viewAllBtn = new JButton("Show all");
        viewAllBtn.addActionListener(e -> showAllToggle());
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        row.add(new JLabel("Window"));
        row.add(viewSizeSpin);
        row.add(viewUnitBox);
        row.add(new JLabel("Go to"));
        row.add(viewGoto);
        row.add(viewAllBtn);
        viewBar.add(viewInfo, BorderLayout.NORTH);
        viewBar.add(viewScroll, BorderLayout.CENTER);
        viewBar.add(row, BorderLayout.SOUTH);
        viewBar.setVisible(false);
        return viewBar;
    }

    private void showAllToggle() {
        if (cur == null || !cur.isHttp()) return;
        if (cur.windowed()) {
            int n = cur.bodyLength();
            if (n > Block.SHOW_ALL_MAX) {
                JOptionPane.showMessageDialog(Ui.window(this), String.format("This body has %,d characters, which is too much to show at once without freezing Burp.%nUse the scroll bar / Go to to move a window over it (up to %,d characters at a time).", n, Block.MAX_WINDOW_CHARS), "Show all", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            if (n > 1_000_000 && JOptionPane.showConfirmDialog(Ui.window(this), String.format("Showing all %,d characters can make Burp slow for a while. Continue?", n), "Show all", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            cur.viewOn = 0;
        } else {
            cur.viewOn = 1;
        }
        cur.invalidateWindow();
        refreshEditor(0);
    }

    /** Moves the window to a new body offset and keeps the editor scrolled to the top (anchor 0) or bottom (anchor 1) so scrolling feels continuous. */
    private void moveWindow(int offset, int anchor) {
        if (cur == null || !cur.isHttp()) return;
        cur.viewOffset = Math.max(0, Math.min(offset, Math.max(0, cur.bodyLength() - 1)));
        cur.invalidateWindow();
        loading = true;
        ta.setText(cur.editorText());
        ta.setCaretPosition(anchor == 1 ? ta.getDocument().getLength() : 0);
        loading = false;
        updateViewBar();
        refresh();
        final javax.swing.JScrollBar v = taScroll.getVerticalScrollBar();
        SwingUtilities.invokeLater(() -> v.setValue(anchor == 1 ? v.getMaximum() : 0));
    }

    /** Search through the whole body: moves the window (if needed) so that body range [s, e) is shown, then selects it. */
    private void showMatchInBody(int s, int e) {
        if (cur == null || !cur.isHttp() || !cur.windowed()) return;
        int[] w = cur.windowRange();
        if (s < w[0] || s >= w[1]) {
            int off = cur.viewUnit == 1 ? cur.moveByLines(s, -2) : Math.max(0, s - cur.viewSize / 4);
            moveWindow(off, 0);
            w = cur.windowRange();
            if (s < w[0] || s >= w[1]) { // the window start was snapped away from the match: start exactly at it
                moveWindow(s, 0);
                w = cur.windowRange();
            }
        }
        int from = cur.editorPosOfBodyOffset(s), to = cur.editorPosOfBodyOffset(Math.min(e, w[1]));
        int len = ta.getDocument().getLength();
        from = Math.max(0, Math.min(from, len));
        to = Math.max(from, Math.min(to, len));
        ta.setCaretPosition(to);
        ta.moveCaretPosition(from);
        final int pos = from;
        SwingUtilities.invokeLater(() -> { // after moveWindow's own scroll reset
            try {
                java.awt.Rectangle r = ta.modelToView2D(pos).getBounds();
                ta.scrollRectToVisible(new java.awt.Rectangle(r.x, r.y - 40, Math.max(r.width, 10), r.height + 80));
            } catch (javax.swing.text.BadLocationException ignored) {
            }
        });
    }

    /** Wheel: scrolls the text; at the top / bottom of the window it moves the window itself by the wheel delta. */
    private void wheelOnEditor(java.awt.event.MouseWheelEvent e) {
        if (cur == null || !cur.isHttp() || !cur.windowed()) return;
        int rot = e.getWheelRotation();
        if (rot == 0) return;
        javax.swing.JScrollBar v = taScroll.getVerticalScrollBar();
        int delta = rot * ta.getFontMetrics(ta.getFont()).getHeight() * 3;
        boolean atBottom = v.getValue() + v.getVisibleAmount() >= v.getMaximum(), atTop = v.getValue() <= v.getMinimum();
        if (rot > 0 && !atBottom) {
            v.setValue(Math.min(v.getMaximum() - v.getVisibleAmount(), v.getValue() + delta));
        } else if (rot < 0 && !atTop) {
            v.setValue(Math.max(v.getMinimum(), v.getValue() + delta));
        } else {
            int[] w = cur.windowRange();
            int off;
            if (cur.viewUnit == 1) off = cur.moveByLines(w[0], 3 * rot);
            else off = w[0] + rot * Math.max(1, cur.viewSize / 20);
            moveWindow(off, rot > 0 ? 1 : 0);
        }
        e.consume();
    }

    /** Shows / hides the window controls and brings them in line with the current layer. */
    private void updateViewBar() {
        if (viewBar == null) return;
        boolean show = cur != null && cur.isHttp() && cur.incBody && (cur.windowed() || cur.bodyLength() >= Block.BAR_AT);
        viewBar.setVisible(show);
        taScroll.setWheelScrollingEnabled(!(cur != null && cur.isHttp() && cur.windowed()));
        if (!show) return;
        viewAdjusting = true;
        try {
            int n = cur.bodyLength();
            boolean win = cur.windowed();
            if (win) {
                int[] w = cur.windowRange();
                viewInfo.setText(String.format("Showing characters %,d - %,d of %,d (scroll with the wheel, the bar or Go to)", w[0] + 1, w[1], n));
                viewScroll.setValues(w[0], Math.max(1, w[1] - w[0]), 0, Math.max(1, n));
                viewScroll.setUnitIncrement(Math.max(1, cur.viewSize / 20));
                viewScroll.setBlockIncrement(Math.max(1, w[1] - w[0]));
            } else {
                viewInfo.setText(String.format("Showing the whole body (%,d characters); Window shows a slice at a time", n));
                viewScroll.setValues(0, 1, 0, 1);
            }
            viewScroll.setEnabled(win);
            viewUnitBox.setSelectedIndex(cur.viewUnit);
            javax.swing.SpinnerNumberModel m = (javax.swing.SpinnerNumberModel) viewSizeSpin.getModel();
            m.setMaximum(cur.viewUnit == 1 ? Block.MAX_WINDOW_LINES : Block.MAX_WINDOW_CHARS);
            m.setMinimum(cur.viewUnit == 1 ? 1 : 10);
            m.setStepSize(cur.viewUnit == 1 ? 10 : 1000);
            m.setValue(Math.max(((Number) m.getMinimum()).intValue(), Math.min(cur.viewSize, ((Number) m.getMaximum()).intValue())));
            viewAllBtn.setText(win ? "Show all" : "Window");
        } finally {
            viewAdjusting = false;
        }
    }

    /** Called when the global settings dialog changed something. */
    void globalsChanged() {
        if (cur != null) loadStyle(cur);
        refresh();
    }

    private void move(int d) {
        int i = list.getSelectedIndex(), j = i + d;
        if (i < 0 || j < 0 || j >= model.size()) return;
        Block b = model.remove(i);
        model.add(j, b);
        list.setSelectedIndex(j);
    }

    private void insert(Block b) {
        int i = list.getSelectedIndex();
        int at = i < 0 ? model.size() : i + 1;
        model.add(at, b);
        list.setSelectedIndex(at);
    }

    private void addCustom() {
        insert(Block.custom("Custom header", st));
    }

    private void duplicate() {
        if (cur != null) insert(cur.duplicate());
    }

    private void remove() {
        int i = list.getSelectedIndex();
        if (i < 0) return;
        model.remove(i);
        if (!model.isEmpty()) list.setSelectedIndex(Math.min(i, model.size() - 1));
        else {
            cur = null;
            refresh();
        }
    }

    private void addImageFromFile() {
        JFileChooser fc = new JFileChooser();
        fc.setFileFilter(new FileNameExtensionFilter("Images", "png", "jpg", "jpeg", "gif", "bmp"));
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            BufferedImage img = ImageIO.read(fc.getSelectedFile());
            if (img == null) throw new IllegalStateException("Not an image");
            insert(Block.image(img));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Could not load image: " + ex.getMessage());
        }
    }

    private void addImageFromClipboard() {
        try {
            Transferable t = Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
            if (t == null || !t.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                JOptionPane.showMessageDialog(this, "The clipboard does not contain an image.");
                return;
            }
            java.awt.Image im = (java.awt.Image) t.getTransferData(DataFlavor.imageFlavor);
            BufferedImage bi = new BufferedImage(im.getWidth(null), im.getHeight(null), BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = bi.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, bi.getWidth(), bi.getHeight());
            g.drawImage(im, 0, 0, null);
            g.dispose();
            insert(Block.image(bi));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Could not read clipboard image: " + ex.getMessage());
        }
    }

    // ================================================================== text operations

    private boolean needSelection() {
        if (cur == null || cur.kind == Block.Kind.IMAGE || cur.kind == Block.Kind.TABLE) return true;
        if (ta.getSelectionStart() == ta.getSelectionEnd()) {
            status.setText("Select some text in the text box first.");
            return true;
        }
        return false;
    }

    private void replaceSel() {
        if (needSelection()) return;
        ta.replaceRange("...", ta.getSelectionStart(), ta.getSelectionEnd());
    }

    private void ellipsizeOutside() {
        if (needSelection()) return;
        String t = ta.getText();
        int s = ta.getSelectionStart(), e = ta.getSelectionEnd();
        int ls = t.lastIndexOf('\n', s - 1) + 1;
        int le = t.indexOf('\n', s);
        if (le < 0) le = t.length();
        e = Math.min(e, le);
        String line = t.substring(ls, le);
        int rs = s - ls, re = e - ls;
        Matcher m = HDR_PREFIX.matcher(line);
        int keep = (m.find() && m.end() <= rs) ? m.end() : 0;
        String before = line.substring(keep, rs), after = line.substring(re);
        ta.replaceRange(line.substring(0, keep) + (before.isEmpty() ? "" : "...") + line.substring(rs, re)
                + (after.isEmpty() ? "" : "..."), ls, le);
    }

    /** mode 0 = delete, 1 = collapse into "...", 2 = keep only (collapse everything else). */
    private void lineOp(int mode) {
        if (cur == null || cur.kind == Block.Kind.IMAGE || cur.kind == Block.Kind.TABLE) return;
        String all = ta.getText();
        int s = ta.getSelectionStart(), e = ta.getSelectionEnd();
        // "Keep only" on a request / response works on the body: the status line and the headers always stay
        int bs = 0;
        if (mode == 2 && cur.isHttp()) {
            String[] hb = Block.splitBody(all);
            if (!hb[0].isEmpty()) {
                bs = hb[0].length() + 2;
                if (bs > all.length()) bs = all.length();
                if (e <= bs - 1 || bs >= all.length()) {
                    status.setText("Keep only works on the body: the status line and headers are left alone. Select lines in the body (use Delete / Collapse, or the Filters, for headers).");
                    return;
                }
                s = Math.max(s, bs);
            }
        }
        String t = all.substring(bs);
        s -= bs;
        e -= bs;
        int eEff = (e > s && e <= t.length() && t.charAt(e - 1) == '\n') ? e - 1 : e;
        int ls = t.lastIndexOf('\n', s - 1) + 1;
        int le = t.indexOf('\n', eEff);
        if (le < 0) le = t.length();
        String pre = t.substring(0, ls), mid = t.substring(ls, le), post = le < t.length() ? t.substring(le + 1) : "";
        String out;
        if (mode == 0) out = pre + post;
        else if (mode == 1) out = pre + "..." + (post.isEmpty() ? "" : "\n" + post);
        else out = (pre.trim().isEmpty() ? "" : "...\n") + mid + (post.trim().isEmpty() ? "" : "\n...");
        out = all.substring(0, bs) + out;
        ta.setText(out);
        ta.setCaretPosition(Math.min(bs + ls, out.length()));
    }

    // ================================================================== rendered HTML

    private void insertImage(BufferedImage img, double pixelRatio) {
        Block b = Block.image(img);
        b.imageMaxWidth = Math.max(40, Math.min(900, (int) Math.round(img.getWidth() / pixelRatio)));
        insert(b);
        status.setText("Added image block " + img.getWidth() + " x " + img.getHeight() + " px.");
    }

    private void renderHtmlAction() {
        String html = "";
        if (cur != null && cur.kind != Block.Kind.IMAGE) {
            String sel = ta.getSelectedText();
            html = (sel != null && !sel.trim().isEmpty()) ? sel : (cur.isHttp() ? cur.bodyText() : ta.getText());
        }
        if (!html.contains("<")) {
            // nothing usable selected: let the user paste / type any HTML to render
            html = promptHtml(html);
            if (html == null) return;
            if (html.trim().isEmpty()) {
                status.setText("No HTML entered.");
                return;
            }
        }
        final String src = html;
        BufferedImage first = Html.render(src, 700, 2.0);
        BufferedImage out = ImagePicker.show(Ui.window(this),
                "Rendered HTML - drag to select the part to include", first, w -> Html.render(src, w, 2.0), 700);
        if (out != null) insertImage(out, 2.0);
    }

    /** Asks for HTML source to render; returns null if cancelled. */
    private String promptHtml(String initial) {
        JTextArea area = new JTextArea(initial, 16, 70);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.add(new JLabel("Paste or type any HTML to render (none was selected / found in the current block):"), BorderLayout.NORTH);
        p.add(new JScrollPane(area), BorderLayout.CENTER);
        int r = JOptionPane.showConfirmDialog(Ui.window(this), p, "Render HTML", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return r == JOptionPane.OK_OPTION ? area.getText() : null;
    }

    private void screenAction() {
        java.awt.Window w = Ui.window(this);
        JSpinner delay = ispin(5, 1, 60, 1);
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        row.add(new JLabel("Delay (seconds):"));
        row.add(delay);
        int r = JOptionPane.showConfirmDialog(w, new Object[]{
                Txt.lines(false, "After you press OK, switch to the view to capture - for example the response's",
                        "Render tab in Burp (press Render there first). The screen is grabbed when the",
                        "countdown ends and you then select the region to include."), row},
                "Capture screen region", JOptionPane.OK_CANCEL_OPTION);
        if (r != JOptionPane.OK_OPTION) return;
        ScreenGrab.grab(ival(delay), (img, ratio) -> {
            BufferedImage out = ImagePicker.show(Ui.window(this), "Select the region to include", img, null, 0);
            if (out != null) insertImage(out, ratio);
        }, msg -> status.setText(msg));
    }

    // ================================================================== annotations

    private void addAnn(Annotation.Type type) {
        if (cur != null && cur.kind == Block.Kind.TABLE) {
            addTableAnn(type, false);
            return;
        }
        if (needSelection()) return;
        Object[] sa = selAnchor();
        String anchor = (String) sa[0];
        int occ = (Integer) sa[1];
        if (anchor.isEmpty()) {
            status.setText("Select some visible text first.");
            return;
        }
        Annotation a = Annotation.create(type, anchor, occ);
        cur.annotations.add(a);
        annModel.addElement(a);
        annList.setSelectedIndex(annModel.size() - 1);
        status.setText("Added " + type + " - tweak its style in the Annotations tab.");
        refresh();
    }

    /** What the editor shows for a terminal layer: the text only (default), or the raw text with visible escape characters. */
    private String termText(Block b) {
        return termBar != null && termBar.showCodes.isSelected() ? Term.show(b.raw) : Term.clean(b.raw);
    }

    /** Shows the terminal layer's text in the editor again (after switching between clean and raw view, or after a paste). */
    private void reloadTerminalEditor() {
        if (cur == null || cur.kind != Block.Kind.TERMINAL) return;
        int caret = ta.getCaretPosition();
        loading = true;
        ta.setText(termText(cur));
        ta.setCaretPosition(Math.min(caret, ta.getDocument().getLength()));
        loading = false;
    }

    /** {anchor text, occurrence} of the editor selection; terminal layers map it onto the visible (escape-free) text. */
    private Object[] selAnchor() {
        String t = ta.getText();
        int s = ta.getSelectionStart(), e = ta.getSelectionEnd();
        String anchor, hay;
        int pos;
        if (cur.kind == Block.Kind.TERMINAL) {
            String raw = Term.unshow(t);
            anchor = Term.strip(raw.substring(s, e));
            hay = cur.text;
            pos = Term.strip(raw.substring(0, s)).length();
        } else {
            anchor = t.substring(s, e);
            hay = t;
            pos = s;
        }
        int occ = 0, idx = anchor.isEmpty() ? -1 : hay.indexOf(anchor);
        while (idx >= 0 && idx < pos) {
            occ++;
            idx = hay.indexOf(anchor, idx + 1);
        }
        return new Object[]{anchor, occ};
    }

    void addTerminal(String preset) {
        Block b = Block.terminal(preset, st);
        insert(b);
        status.setText("Added a '" + preset + "' terminal - paste your command output into the Content tab (ANSI colours are kept).");
    }

    private void addTableAnn(Annotation.Type type, boolean wholeRows) {
        int[] sel = tableEd.selection();
        if (sel == null) {
            status.setText("Select one or more table cells first.");
            return;
        }
        int lastCol = Math.max(0, tableEd.table().getColumnCount() - 1);
        String anchor = Block.cellAnchor(sel[0], wholeRows ? 0 : sel[1], sel[2], wholeRows ? lastCol : sel[3]);
        Annotation an = Annotation.create(type, anchor, 0);
        cur.annotations.add(an);
        annModel.addElement(an);
        annList.setSelectedIndex(annModel.size() - 1);
        status.setText("Added " + type + " on the selected table cells.");
        refresh();
    }

    /** Drops a free element in the middle of what is visible in the preview; the user then drags it into place. */
    void addFree(Annotation.Type type) {
        addFree(type, null);
    }

    /** @param at where to drop it (canvas pixels, 1x); null = the middle of the visible preview */
    void addFree(Annotation.Type type, java.awt.geom.Point2D at) {
        Block host = cur != null && !cur.overlay ? cur : null;
        if (host == null) for (int i = 0; i < model.size() && host == null; i++) if (!model.get(i).overlay) host = model.get(i);
        if (host == null) return;
        commitHistory();
        java.awt.geom.Point2D c = at != null ? at : preview.viewCenter1x();
        Annotation an = Annotation.createFree(type, c.getX(), c.getY());
        host.annotations.add(an);
        if (host != cur) list.setSelectedValue(host, true);
        else annModel.addElement(an);
        annList.setSelectedValue(an, true);
        renderNow();
        preview.setSelected(an);
        loadAnn();
        commitHistory();
        onChanged.run();
        status.setText("Added " + type + " - drag it into place in the preview.");
    }

    private void maybePopup(java.awt.event.MouseEvent e) {
        if (e.isPopupTrigger()) elementsMenu().show(e.getComponent(), e.getX(), e.getY());
    }

    /** Right-click menu: every element, aimed at the currently selected text / table cells. */
    private JPopupMenu elementsMenu() {
        JPopupMenu m = new JPopupMenu();
        boolean tbl = cur != null && cur.kind == Block.Kind.TABLE;
        Object[][] els = {{"Box", Icons.box(), Annotation.Type.BOX}, {"Arrow", Icons.arrow(), Annotation.Type.ARROW},
                {"Pixelate", Icons.pixelate(), Annotation.Type.PIXELATE}, {"Blur", Icons.blur(), Annotation.Type.BLUR}};
        for (Object[] el : els) {
            JMenuItem mi = item((String) el[0] + (tbl ? " around selected cells" : " on selection"), "Attach to the selected " + (tbl ? "cells" : "text"), e -> addAnn((Annotation.Type) el[2]));
            mi.setIcon((javax.swing.Icon) el[1]);
            m.add(mi);
        }
        if (tbl) {
            m.addSeparator();
            m.add(item("Box around whole row(s)", "Box spanning every column of the selected rows", e -> addTableAnn(Annotation.Type.BOX, true)));
            m.add(item("Arrow to whole row(s)", "Arrow pointing at the selected rows", e -> addTableAnn(Annotation.Type.ARROW, true)));
        } else {
            m.addSeparator();
            m.add(item("Replace selection with ...", "Replace the selected text with ...", e -> replaceSel()));
            m.add(item("Keep selection, ... the rest of the line", "Keep the header name and the selection, replace the rest of the line with ...", e -> ellipsizeOutside()));
            m.addSeparator();
            m.add(item("Delete line(s)", "Delete the selected line(s)", e -> lineOp(0)));
            m.add(item("Collapse line(s) to ...", "Replace the selected line(s) with a single ... line", e -> lineOp(1)));
            m.add(item("Keep only selected line(s)", "Keep only the selected line(s), collapse the rest into ...", e -> lineOp(2)));
            m.addSeparator();
            m.add(item("Render selection as HTML...", "Render the selected HTML and pick a region to add as an image layer", e -> renderHtmlAction()));
        }
        return m;
    }

    /** Inserts one of the table templates as a new layer. */
    void addTable(String template) {
        java.util.List<java.util.List<String>> rows = Templates.all().get(template);
        if (rows == null) return;
        Block b = Block.table(template, rows, st);
        insert(b);
        status.setText("Added table '" + template + "' - edit it in the Content tab, drag it into place in the preview.");
    }

    // ================================================================== right-click menu in the preview

    private void deleteLayer(Block b) {
        int i = b == null ? -1 : model.indexOf(b);
        if (i < 0) return;
        commitHistory();
        model.remove(i);
        if (!model.isEmpty()) list.setSelectedIndex(Math.min(i, model.size() - 1));
        else {
            cur = null;
            refresh();
        }
        renderNow();
        commitHistory();
        onChanged.run();
        status.setText("Deleted the layer.");
    }

    private void alignTo(int idx) {
        if (cur == null) return;
        commitHistory();
        cur.align = idx;
        cur.offX = 0;
        loadStyle(cur);
        renderNow();
        commitHistory();
        onChanged.run();
    }

    /** Menu for a right-click in the preview: delete / manage what was clicked, and add elements right there. */
    private void previewMenu(Component invoker, int x, int y, Annotation an, Block layer, java.awt.geom.Point2D at) {
        JPopupMenu m = new JPopupMenu();
        if (an != null) {
            m.add(item("Delete " + an.type.name().toLowerCase(), "Remove this element (Del)", e -> deleteAnnotation(an)));
            m.add(item("Reset position / size", "Snap the element back to its text", e -> resetAdjust()));
            m.addSeparator();
        } else if (layer != null) {
            m.add(item("Delete layer", "Remove this layer (Del)", e -> deleteLayer(layer)));
            m.add(item("Duplicate layer", "Copy this layer", e -> duplicate()));
            m.add(item("Move up", "Draw it earlier (further back / higher in the list)", e -> move(-1)));
            m.add(item("Move down", "Draw it later (further forward / lower in the list)", e -> move(1)));
            if (!layer.overlay) m.add(item("Crop...", "Crop / cut out parts of this layer", e -> cropLayer()));
            m.add(item("Reset position and size", "Undo drag-moves and resizes of this layer", e -> resetLayer()));
            if (!layer.overlay) {
                javax.swing.JMenu al = new javax.swing.JMenu("Align on canvas");
                al.add(item("Left", "Snap to the left edge", e -> alignTo(0)));
                al.add(item("Centre", "Centre horizontally", e -> alignTo(1)));
                al.add(item("Right", "Snap to the right edge", e -> alignTo(2)));
                m.add(al);
            }
            m.addSeparator();
        }
        javax.swing.JMenu add = new javax.swing.JMenu("Add here");
        Object[][] els = {{"Box", Icons.box(), Annotation.Type.BOX}, {"Arrow", Icons.arrow(), Annotation.Type.ARROW},
                {"Pixelate", Icons.pixelate(), Annotation.Type.PIXELATE}, {"Blur", Icons.blur(), Annotation.Type.BLUR}};
        for (Object[] el : els) {
            JMenuItem mi = item((String) el[0], "Add a free " + el[0] + " at this spot", e -> addFree((Annotation.Type) el[2], at));
            mi.setIcon((javax.swing.Icon) el[1]);
            add.add(mi);
        }
        m.add(add);
        m.show(invoker, x, y);
    }

    // ================================================================== search in the content editor

    private void installFindKey() {
        int mask;
        try {
            mask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        } catch (java.awt.HeadlessException e) {
            mask = java.awt.event.InputEvent.CTRL_DOWN_MASK;
        }
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F, mask), "pt-find");
        getActionMap().put("pt-find", new javax.swing.AbstractAction() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (!search.isVisible()) return; // image / table layers have no text to search
                tabs.setSelectedIndex(0);
                search.focusField();
            }
        });
    }

    /** Search continues into the next / previous layer whose text contains a match (request -> response -> ...). */
    private boolean jumpLayer(int dir, java.util.regex.Pattern pat) {
        int n = model.size(), i0 = model.indexOf(cur);
        if (i0 < 0) return false;
        for (int st2 = 1; st2 < n; st2++) {
            int i = ((i0 + dir * st2) % n + n) % n;
            Block b = model.get(i);
            if (b.overlay || b.kind == Block.Kind.IMAGE || b.kind == Block.Kind.TABLE) continue;
            String t = b.kind == Block.Kind.TERMINAL ? termText(b) : b.text;
            if (t != null && pat.matcher(t).find()) {
                list.setSelectedValue(b, true);
                return true;
            }
        }
        return false;
    }

    private void removeAnn() {
        Annotation a = annList.getSelectedValue();
        if (a == null || cur == null) return;
        cur.annotations.remove(a);
        annModel.removeElement(a);
        refresh();
    }

    private void resetLayer() {
        if (cur == null) return;
        commitHistory();
        cur.offX = cur.offY = cur.boxW = cur.imageW = 0;
        renderNow();
        commitHistory();
        onChanged.run();
    }

    private void resetAdjust() {
        Annotation a = annList.getSelectedValue();
        if (a == null) return;
        a.offL = a.offT = a.offR = a.offB = 0;
        a.dx = 0;
        a.dy = 0;
        loadAnn();
        refresh();
    }

    private void reanchor() {
        Annotation a = annList.getSelectedValue();
        if (a == null || needSelection()) return;
        Object[] sa = selAnchor();
        if (((String) sa[0]).isEmpty()) return;
        a.anchor = (String) sa[0];
        a.occurrence = (Integer) sa[1];
        annList.repaint();
        refresh();
    }

    private void loadAnn() {
        Annotation a = annList.getSelectedValue();
        preview.setSelected(a);
        boolean was = loading;
        loading = true;
        boolean has = a != null;
        for (Component c : new Component[]{aColor, aWidth, aPad, aFull, aBlock, aAngle, aLen, aHead, aEdge, aDx, aDy, aStrength})
            c.setEnabled(has);
        if (has) {
            aColor.set(a.color);
            aWidth.setValue(a.width);
            aPad.setValue(a.pad);
            aFull.setSelected(a.fullWidth);
            aBlock.setSelected(a.blockArrow);
            aAngle.setValue(a.angle);
            aLen.setValue(a.length);
            aHead.setValue(a.headSize);
            aEdge.setSelectedItem(a.edge);
            aDx.setValue(a.dx);
            aDy.setValue(a.dy);
            aStrength.setValue(a.strength);
            boolean arrow = a.type == Annotation.Type.ARROW, fx = a.type == Annotation.Type.PIXELATE || a.type == Annotation.Type.BLUR;
            aColor.setEnabled(!fx);
            aWidth.setEnabled(!fx);
            aBlock.setEnabled(arrow);
            aAngle.setEnabled(arrow);
            aLen.setEnabled(arrow);
            aHead.setEnabled(arrow);
            aEdge.setEnabled(arrow);
            aDx.setEnabled(arrow);
            aDy.setEnabled(arrow);
            aStrength.setEnabled(fx);
        }
        loading = was;
    }

    private void annChanged() {
        Annotation a = annList.getSelectedValue();
        if (loading || a == null) return;
        a.color = aColor.get();
        a.width = dval(aWidth);
        a.pad = ival(aPad);
        a.fullWidth = aFull.isSelected();
        a.blockArrow = aBlock.isSelected();
        a.angle = dval(aAngle);
        a.length = ival(aLen);
        a.headSize = ival(aHead);
        a.edge = (Annotation.Edge) aEdge.getSelectedItem();
        a.dx = ival(aDx);
        a.dy = ival(aDy);
        a.strength = ival(aStrength);
        refresh();
    }

    // ================================================================== rendering / export

    void refresh() {
        timer.restart();
        if (histTimer != null) histTimer.restart();
        onChanged.run();
    }

    BufferedImage renderNow() {
        Renderer.Result res = Renderer.renderFull(blocks(), st, scale, maxWidth, maxHeight, ratio, side, frame);
        lastRes = res;
        last = res.image;
        preview.setResult(res);
        if (winPanel != null) winPanel.setImage(last);
        int lw = (int) Math.round(last.getWidth() / scale), lh = (int) Math.round(last.getHeight() / scale);
        String warn = (lh > 1400) ? "   |   Tall screenshot - lower max lines or drop some headers" : (maxWidth == 0 && lw > 1200) ? "   |   Wide screenshot - set a max width to wrap it" : "";
        if (res.heightNote != null) warn = "   |   " + res.heightNote;
        status.setText("Output: " + last.getWidth() + " x " + last.getHeight() + " px (scale " + scale + "x)" + warn);
        return last;
    }

    private void openWindow() {
        if (win != null) {
            win.toFront();
            return;
        }
        winPanel = new PreviewPanel();
        win = new JFrame("Screenshot preview");
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 3));
        JComboBox<String> zoom = new JComboBox<>(new String[]{"Fit width", "25%", "50%", "75%", "100%", "150%"});
        zoom.addActionListener(e -> {
            String s = (String) zoom.getSelectedItem();
            winPanel.setZoom(s.startsWith("Fit") ? 0 : Integer.parseInt(s.replace("%", "")) / 100.0);
        });
        bar.add(new JLabel("Zoom"));
        bar.add(zoom);
        bar.add(btn("Copy image", "Copy to clipboard", e -> copy()));
        bar.add(btn("Save PNG...", "Save as PNG", e -> save()));
        win.getContentPane().add(bar, BorderLayout.NORTH);
        win.getContentPane().add(new JScrollPane(winPanel), BorderLayout.CENTER);
        win.setSize(1000, 750);
        win.setLocationRelativeTo(this);
        win.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                win = null;
                winPanel = null;
            }
        });
        win.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        winPanel.setImage(renderNow());
        win.setVisible(true);
    }

    /** Stops the background timers (the tab is going away or the extension is unloading). */
    void stopTimers() {
        timer.stop();
        if (histTimer != null) histTimer.stop();
    }

    void disposeWindows() {
        if (win != null) win.dispose();
    }

    private void copy() {
        final BufferedImage img = renderNow();
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new Transferable() {
            public DataFlavor[] getTransferDataFlavors() {
                return new DataFlavor[]{DataFlavor.imageFlavor};
            }

            public boolean isDataFlavorSupported(DataFlavor f) {
                return DataFlavor.imageFlavor.equals(f);
            }

            public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
                if (!isDataFlavorSupported(f)) throw new UnsupportedFlavorException(f);
                return img;
            }
        }, null);
        status.setText("Copied " + img.getWidth() + " x " + img.getHeight() + " px image to the clipboard.");
    }

    private void share() {
        BufferedImage img = renderNow();
        String title = titleSupplier.get();
        Persist.Snap snap = new Persist.Snap(captureId == null ? java.util.UUID.randomUUID().toString() : captureId, title, scale, maxWidth, frame, blocks());
        snap.maxHeight = maxHeight;
        snap.ratio = ratio;
        snap.side = side;
        ShareDialog.open(Ui.window(this), img, snap, ShareDialog.suggestedName(title));
    }

    /** The Save PNG checkbox remembers the last choice for this session (default: encrypt, whenever encryption is on). */
    private static boolean lastEncryptChoice = true;

    private void save() {
        JFileChooser fc = new JFileChooser();
        fc.setFileFilter(new FileNameExtensionFilter("PNG image", "png"));
        File shotDir = Persist.defaultShotDir();
        if (shotDir != null) fc.setCurrentDirectory(shotDir);
        fc.setSelectedFile(new File("screenshot.png"));
        // encryption option: follows the BurpShot encryption setting (Storage...)
        int encState = Persist.screenshotEncryptionState();
        JCheckBox enc = new JCheckBox("Encrypt with my BurpShot password");
        String[] noteLines;
        if (encState == 2) {
            enc.setSelected(lastEncryptChoice);
            noteLines = new String[]{"Saved as <name>.png.bsv.", "Open it again with Storage... >", "Open a capture file...", "Untick for a normal PNG (for the report)."};
        } else if (encState == 1) {
            enc.setEnabled(false);
            noteLines = new String[]{"Encryption is on but locked.", "Unlock it first (yellow bar or Storage...)."};
        } else {
            enc.setEnabled(false);
            noteLines = new String[]{"Encryption is off.", "Turn it on under Storage... to be able", "to save encrypted screenshots."};
        }
        JPanel acc = new JPanel(new BorderLayout(0, 6));
        acc.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        acc.add(enc, BorderLayout.NORTH);
        acc.add(Txt.lines(true, noteLines), BorderLayout.CENTER);
        fc.setAccessory(acc);
        Component parent = Ui.window(this);
        if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) return;
        boolean encrypted = enc.isEnabled() && enc.isSelected();
        if (enc.isEnabled()) lastEncryptChoice = encrypted;
        try {
            File out = Persist.writeScreenshot(fc.getSelectedFile(), renderNow(), encrypted);
            status.setText("Saved " + out.getName() + (encrypted ? " (encrypted)" : " (not encrypted)"));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Save failed: " + ex.getMessage());
        }
    }

    // ================================================================== access for AI agents (MCP); Swing thread only

    /**
     * Runs an edit made through MCP as one undo step: the editor, lists and preview are reloaded from the model afterwards, so the
     * user sees (and can undo) exactly what the agent did. {@code focus} (or the current layer) is selected when it is done.
     */
    <T> T agent(Block focus, java.util.function.Supplier<T> edit) {
        commitHistory();
        T r = edit.get();
        Block keep = focus != null && model.contains(focus) ? focus : cur != null && model.contains(cur) ? cur : null;
        if (keep == null && !model.isEmpty()) keep = model.get(0);
        if (keep != null) {
            if (keep == list.getSelectedValue()) select(keep);
            else list.setSelectedValue(keep, true); // the selection listener loads it
        } else {
            cur = null;
            refresh();
        }
        renderNow();
        commitHistory();
        onChanged.run();
        return r;
    }

    Block agentCurrent() {
        return cur;
    }

    int agentIndexOf(Block b) {
        return model.indexOf(b);
    }

    void agentSetScale(double v) {
        scaleSpin.setValue(Math.max(1, Math.min(4, v)));
        scale = ((Number) scaleSpin.getValue()).doubleValue();
    }

    void agentSetMaxWidth(int w) {
        widthSpin.setValue(Math.max(0, Math.min(5000, w)));
        maxWidth = ival(widthSpin);
    }

    void agentSetMaxHeight(int h) {
        setMaxHeight(h);
    }

    void agentSetRatio(double r) {
        setRatio(r);
    }

    void agentSetFrame(Border f) {
        frame = f == null || f.isNone() ? null : f.copy();
    }

    /** Adds a layer at {@code at} (clamped; negative = after the selected layer, or at the end). */
    void agentInsert(Block b, int at) {
        int i = at >= 0 ? Math.min(at, model.size()) : list.getSelectedIndex() < 0 ? model.size() : list.getSelectedIndex() + 1;
        model.add(i, b);
    }

    void agentRemove(Block b) {
        model.removeElement(b);
        if (cur == b) cur = null;
    }

    void agentMove(Block b, int to) {
        int i = model.indexOf(b);
        if (i < 0) return;
        model.remove(i);
        model.add(Math.max(0, Math.min(to, model.size())), b);
    }

    void agentReplace(Block old, Block nb) {
        int i = model.indexOf(old);
        if (i >= 0) model.set(i, nb);
    }

    boolean agentUndo() {
        commitHistory();
        if (undo.isEmpty()) return false;
        undo();
        return true;
    }

    boolean agentRedo() {
        commitHistory();
        if (redo.isEmpty()) return false;
        redo();
        return true;
    }

    void agentCopyImage() {
        copy();
    }

    String agentStatus() {
        return status.getText();
    }

    Renderer.Result agentResult() {
        if (lastRes == null) renderNow();
        return lastRes;
    }

    /** A freehand stroke (pencil / brush / eraser) on the drawing layer; points are in canvas pixels at 1x. */
    void agentStroke(PaintTool t, java.util.List<java.awt.geom.Point2D> pts, Color c, int size, int opacity) {
        if (last == null) renderNow();
        penColorBtn.set(c);
        penSizeSpin.setValue(Math.max(1, Math.min(200, size)));
        penOpacitySpin.setValue(Math.max(5, Math.min(100, opacity)));
        paintStroke(t, pts);
    }

    void agentFill(double x1x, double y1x, Color c, int tolerance) {
        if (last == null) renderNow();
        penColorBtn.set(c);
        tolSpin.setValue(Math.max(0, Math.min(100, tolerance)));
        bucketFill(x1x, y1x);
    }

    /** Erase or crop an image layer; the rectangle is in canvas pixels at 1x. Returns the status line the UI would show. */
    String agentRegion(Block b, java.awt.geom.Rectangle2D r1x, boolean crop) {
        list.setSelectedValue(b, true);
        renderNow();
        Rectangle dev = new Rectangle((int) Math.round(r1x.getX() * scale), (int) Math.round(r1x.getY() * scale),
                (int) Math.round(r1x.getWidth() * scale), (int) Math.round(r1x.getHeight() * scale));
        if (crop) cropRegion(dev);
        else eraseRegion(dev);
        return status.getText();
    }

    /** Removes a horizontal / vertical band (1x pixels of the layer, from its top-left) from an image layer and joins the rest. */
    boolean agentCutBand(Block b, double start1x, double size1x, boolean horizontal) {
        if (b.kind != Block.Kind.IMAGE || b.image == null || b.overlay) return false;
        renderNow();
        Renderer.Layer l = layerOfBlock(b);
        double disp1x = l == null ? b.image.getWidth() / scale : l.body.width / scale;
        double k = disp1x / b.image.getWidth();
        int total = horizontal ? b.image.getHeight() : b.image.getWidth();
        int s0 = (int) Math.max(0, Math.round(start1x / k)), n = (int) Math.round(size1x / k);
        n = Math.min(n, total - s0);
        if (n < 1 || n >= total) return false;
        Rectangle r = horizontal ? new Rectangle(0, s0, b.image.getWidth(), n) : new Rectangle(s0, 0, n, b.image.getHeight());
        ImagePicker.Cut cut = ImagePicker.cutOutBand(b.image, r, horizontal);
        b.offX += cut.dx * k;
        b.offY += cut.dy * k;
        b.imageW = cut.img.getWidth() * k;
        b.image = cut.img;
        return true;
    }

    /** Turns a text / table / terminal layer into an image layer (what Crop does without the dialog). */
    Block agentRasterize(Block b, boolean replace) {
        BufferedImage ras = rasterize(b);
        Block nb = Block.image(ras);
        nb.imageW = ras.getWidth() / scale;
        nb.offX = b.offX;
        nb.offY = b.offY;
        nb.label = b.label;
        int at = model.indexOf(b);
        if (replace) {
            nb.beside = b.beside;
            nb.separatorAfter = b.separatorAfter;
            model.set(at, nb);
        } else {
            model.add(at + 1, nb);
        }
        return nb;
    }

    /** The drawing layer (created if needed) - used to clear it. */
    Block agentDrawingLayer() {
        return drawingLayer(false);
    }
}
