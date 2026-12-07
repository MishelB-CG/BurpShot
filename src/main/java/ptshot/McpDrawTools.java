package ptshot;

import ptshot.McpJson.Args;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static ptshot.McpJson.*;
import static ptshot.McpTools.CAPTURE;
import static ptshot.McpTools.LAYER;

/** MCP tools for annotations (box, arrow, pixelate, blur), free drawing and image-layer editing (erase, crop, cut out). */
final class McpDrawTools {
    private McpDrawTools() {}

    private static final Map<String, Object> ANN = integer("0-based annotation index within the layer (see list_annotations).");

    private static Object[] styleProps() {
        return new Object[]{
                "color", color("Stroke colour (box, arrow)."), "width", num("Stroke width, 0.5-40 (stem width of a block arrow)."), "padding", integer("Space around the anchored text, 0-100 px."),
                "full_width", bool("Stretch to the full width of the layer's text."), "block_arrow", bool("Arrow: filled block arrow instead of a line."),
                "angle", num("Arrow direction in degrees: 0 = right, 90 = down, 180 = left, 270 = up."), "length", integer("Arrow length, 1-2000 px."),
                "head_size", integer("Arrow head size, 1-200 px."), "edge", enumOf("Arrow: which edge of the text it starts from.", "BOTTOM", "TOP", "LEFT", "RIGHT", "CENTER"),
                "dx", integer("Arrow: shift in x, -2000..2000 px."), "dy", integer("Arrow: shift in y."),
                "strength", integer("Pixelate cell size / blur radius, 1-100."),
                "adjust_left", num("Manual edge adjustments in px (what dragging a handle does)."), "adjust_top", num(null), "adjust_right", num(null), "adjust_bottom", num(null)};
    }

    private static Object[] concat(Object[] a, Object[] b) {
        Object[] o = new Object[a.length + b.length];
        System.arraycopy(a, 0, o, 0, a.length);
        System.arraycopy(b, 0, o, a.length, b.length);
        return o;
    }

    static void applyAnn(Annotation n, Args a) {
        n.color = a.color("color", n.color);
        n.width = a.dbl("width", 0.5, 40, n.width);
        n.pad = a.integer("padding", 0, 100, n.pad);
        n.fullWidth = a.bool("full_width", n.fullWidth);
        n.blockArrow = a.bool("block_arrow", n.blockArrow);
        n.angle = a.dbl("angle", -360, 360, n.angle);
        n.length = a.integer("length", 1, 2000, n.length);
        n.headSize = a.integer("head_size", 1, 200, n.headSize);
        String e = a.word("edge", "BOTTOM", "TOP", "LEFT", "RIGHT", "CENTER");
        if (e != null) n.edge = Annotation.Edge.valueOf(e);
        n.dx = a.integer("dx", -2000, 2000, n.dx);
        n.dy = a.integer("dy", -2000, 2000, n.dy);
        n.strength = a.integer("strength", 1, 100, n.strength);
        n.offL = a.dbl("adjust_left", -2000, 2000, n.offL);
        n.offT = a.dbl("adjust_top", -2000, 2000, n.offT);
        n.offR = a.dbl("adjust_right", -2000, 2000, n.offR);
        n.offB = a.dbl("adjust_bottom", -2000, 2000, n.offB);
    }

    static Map<String, Object> annInfo(Block b, Annotation n, int i) {
        Map<String, Object> m = map("index", i, "type", n.type.name());
        if (n.free) {
            m.put("free", map("x", n.fx, "y", n.fy, "width", n.fw, "height", n.fh));
        } else if (n.anchor.startsWith("\u0001b:")) {
            String[] p = n.anchor.substring(3).split(":");
            m.put("cells", map("from_row", Integer.parseInt(p[0]), "from_column", Integer.parseInt(p[1]), "to_row", Integer.parseInt(p[2]), "to_column", Integer.parseInt(p[3])));
        } else {
            m.put("text", n.anchor);
            m.put("occurrence", n.occurrence);
        }
        m.put("anchor_found", b.hasAnchor(n));
        m.put("color", hex(n.color));
        m.put("width", n.width);
        m.put("padding", n.pad);
        m.put("full_width", n.fullWidth);
        if (n.type == Annotation.Type.ARROW) {
            m.put("block_arrow", n.blockArrow);
            m.put("angle", n.angle);
            m.put("length", n.length);
            m.put("head_size", n.headSize);
            m.put("edge", n.edge.name());
            m.put("dx", n.dx);
            m.put("dy", n.dy);
        }
        if (n.type == Annotation.Type.PIXELATE || n.type == Annotation.Type.BLUR) m.put("strength", n.strength);
        if (n.offL != 0 || n.offT != 0 || n.offR != 0 || n.offB != 0) m.put("adjust", map("left", n.offL, "top", n.offT, "right", n.offR, "bottom", n.offB));
        return m;
    }

    private static int occurrences(String hay, String needle) {
        int n = 0, i = hay.indexOf(needle);
        while (i >= 0) {
            n++;
            i = hay.indexOf(needle, i + 1);
        }
        return n;
    }

    private static Annotation get(Block b, Args a) {
        int i = a.integer("annotation");
        if (i < 0 || i >= b.annotations.size()) throw new IllegalArgumentException("annotation " + i + " does not exist (the layer has " + b.annotations.size() + ")");
        return b.annotations.get(i);
    }

    static void register(McpTools t) {
        // ---------------------------------------------------------------- annotations
        t.add("list_annotations", "The annotations (boxes, arrows, pixelate, blur) on a layer with all their settings and whether their anchor text is still found.", true,
                schema(NONE, "capture", CAPTURE, "layer", LAYER), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    List<Object> l = new ArrayList<>();
                    for (int i = 0; i < b.annotations.size(); i++) l.add(annInfo(b, b.annotations.get(i), i));
                    return map("layer", cp.agentIndexOf(b), "annotations", l);
                });

        t.add("add_annotation", "Add a Box, Arrow, Pixelate (hide a secret) or Blur. Attach it to TEXT of the layer (it follows the text when it is edited), to TABLE CELLS, or place it FREE on the canvas. Pixelate / blur destroy the pixels under them in the output - use them to hide secrets.", false,
                schema(new String[]{"type"}, concat(new Object[]{"capture", CAPTURE, "layer", LAYER, "type", enumOf("What to add.", "BOX", "ARROW", "PIXELATE", "BLUR"),
                        "text", str("Attach to this exact text of the layer (visible text for terminals)."), "occurrence", integer("Which occurrence of the text, 0-based (default 0)."),
                        "cells", obj("Attach to table cells.", "from_row", integer(null), "from_column", integer(null), "to_row", integer(null), "to_column", integer(null)),
                        "whole_rows", bool("With cells: span all columns."),
                        "free", obj("Place on the canvas instead (1x pixel coordinates; arrows use only x / y as their start point).", "x", num(null), "y", num(null), "width", num("Default 200 (box) / 150."), "height", num("Default 64 (box) / 40."))}, styleProps())), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    Annotation.Type type = Annotation.Type.valueOf(a.word("type", "BOX", "ARROW", "PIXELATE", "BLUR"));
                    Annotation n;
                    Block host = b;
                    if (a.given("free")) {
                        Args f = a.obj("free");
                        n = Annotation.createFree(type, 0, 0);
                        double w = f.dbl("width", 1, 20000, n.fw), h = f.dbl("height", 1, 20000, n.fh);
                        n.fx = f.dbl("x", -20000, 20000, 0);
                        n.fy = f.dbl("y", -20000, 20000, 0);
                        if (type != Annotation.Type.ARROW) {
                            n.fw = w;
                            n.fh = h;
                        }
                        if (host.overlay) throw new IllegalArgumentException("Free elements cannot live on the Drawing layer; choose another layer.");
                    } else if (a.given("cells")) {
                        if (b.kind != Block.Kind.TABLE) throw new IllegalArgumentException("'cells' is for table layers");
                        Args c = a.obj("cells");
                        int rows = b.rows.size(), cols = Math.max(1, McpTools.maxCols(b));
                        int r0 = c.integer("from_row", 0, rows - 1, 0), c0 = c.integer("from_column", 0, cols - 1, 0);
                        int r1 = c.integer("to_row", 0, rows - 1, r0), c1 = c.integer("to_column", 0, cols - 1, c0);
                        boolean wr = a.bool("whole_rows", false);
                        n = Annotation.create(type, Block.cellAnchor(r0, wr ? 0 : c0, r1, wr ? cols - 1 : c1), 0);
                    } else if (a.given("text")) {
                        String txt = a.str("text");
                        if (txt.isEmpty()) throw new IllegalArgumentException("'text' is empty");
                        int occ = a.integer("occurrence", 0, 100000, 0);
                        if (b.kind == Block.Kind.IMAGE) throw new IllegalArgumentException("image layers have no text; use 'free'");
                        if (b.kind != Block.Kind.TABLE) {
                            int have = occurrences(b.text, txt);
                            if (have == 0) throw new IllegalArgumentException("the text does not occur in layer " + cp.agentIndexOf(b));
                            if (occ >= have) throw new IllegalArgumentException("the text occurs only " + have + " time(s); 'occurrence' is 0-based");
                        } else if (!b.hasAnchor(Annotation.create(type, txt, 0))) {
                            throw new IllegalArgumentException("no table cell contains that text");
                        }
                        n = Annotation.create(type, txt, occ);
                    } else {
                        throw new IllegalArgumentException("say what to attach to: 'text', 'cells' or 'free'");
                    }
                    if (host.annotations.size() >= Store.MAX_ANNOTATIONS) throw new IllegalArgumentException("too many annotations on this layer");
                    applyAnn(n, a);
                    final Annotation fn = n;
                    cp.agent(host, () -> {
                        host.annotations.add(fn);
                        return null;
                    });
                    return annInfo(host, fn, host.annotations.indexOf(fn));
                });

        t.add("update_annotation", "Change an annotation: its style, its free position, or re-attach it to other text.", false,
                schema(new String[]{"annotation"}, concat(new Object[]{"capture", CAPTURE, "layer", LAYER, "annotation", ANN,
                        "text", str("Re-attach to this text."), "occurrence", integer("Which occurrence, 0-based."),
                        "free", obj("New canvas position of a free element (1x px).", "x", num(null), "y", num(null), "width", num(null), "height", num(null))}, styleProps())), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    Annotation n = get(b, a);
                    cp.agent(b, () -> {
                        if (a.given("text")) {
                            if (n.free) throw new IllegalArgumentException("a free element is not attached to text");
                            String txt = a.str("text");
                            int occ = a.integer("occurrence", 0, 100000, 0);
                            if (b.kind != Block.Kind.TABLE && occurrences(b.text, txt) <= occ) throw new IllegalArgumentException("that text / occurrence is not in the layer");
                            n.anchor = txt;
                            n.occurrence = occ;
                        }
                        if (a.given("free")) {
                            if (!n.free) throw new IllegalArgumentException("only free elements have a canvas position");
                            Args f = a.obj("free");
                            n.fx = f.dbl("x", -20000, 20000, n.fx);
                            n.fy = f.dbl("y", -20000, 20000, n.fy);
                            n.fw = f.dbl("width", 1, 20000, n.fw);
                            n.fh = f.dbl("height", 1, 20000, n.fh);
                        }
                        applyAnn(n, a);
                        return null;
                    });
                    return annInfo(b, n, b.annotations.indexOf(n));
                });

        t.add("delete_annotation", "Delete one annotation of a layer.", false, schema(new String[]{"annotation"}, "capture", CAPTURE, "layer", LAYER, "annotation", ANN), a -> {
            CapturePanel cp = t.capture(a);
            Block b = t.layer(cp, a);
            Annotation n = get(b, a);
            cp.agent(b, () -> {
                b.annotations.remove(n);
                return null;
            });
            return map("remaining", b.annotations.size());
        });

        t.add("reset_annotation_adjustments", "Drop the manual edge adjustments (and arrow shift) of an annotation, so it fits its anchor again.", false,
                schema(new String[]{"annotation"}, "capture", CAPTURE, "layer", LAYER, "annotation", ANN), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layer(cp, a);
                    Annotation n = get(b, a);
                    cp.agent(b, () -> {
                        n.offL = n.offT = n.offR = n.offB = 0;
                        n.dx = n.dy = 0;
                        return null;
                    });
                    return annInfo(b, n, b.annotations.indexOf(n));
                });

        // ---------------------------------------------------------------- layout, drawing, image editing
        t.add("get_layout", "Where every layer is on the canvas, in 1x pixels (the coordinates that free annotations, drawing and the region tools use), plus the output size. Call it after changes if you need positions.", true,
                schema(NONE, "capture", CAPTURE), a -> {
                    CapturePanel cp = t.capture(a);
                    Renderer.Result res = cp.agentResult();
                    double s = cp.scale();
                    List<Object> l = new ArrayList<>();
                    for (Renderer.Layer ly : res.layers) {
                        l.add(map("layer", cp.agentIndexOf(ly.block), "label", ly.block.label, "x", ly.rect.x / s, "y", ly.rect.y / s, "width", ly.rect.width / s, "height", ly.rect.height / s,
                                "body", map("x", ly.body.x / s, "y", ly.body.y / s, "width", ly.body.width / s, "height", ly.body.height / s)));
                    }
                    return map("canvas_width", res.image.getWidth() / s, "canvas_height", res.image.getHeight() / s, "output_pixels", res.image.getWidth() + "x" + res.image.getHeight(), "scale", s, "layers", l);
                });

        Map<String, Object> pts = arr(arr(num(null), null), "Points [x, y] in canvas pixels (1x), at least one, at most 5000. Two or more are joined by a line.");
        t.add("draw_stroke", "Draw freehand on the Drawing layer (created on first use, on top of everything): pencil (hard), brush (soft, with opacity) or eraser. Pass several points for a line / polyline. For arrows and boxes prefer add_annotation.", false,
                schema(new String[]{"tool", "points"}, "capture", CAPTURE, "tool", enumOf("Pencil, brush or eraser.", "pencil", "brush", "eraser"), "points", pts,
                        "color", color("Default #DC1E1E."), "size", integer("Pen width in 1x px, 1-200 (default 4)."), "opacity", integer("Brush opacity 5-100 (default 100).")), a -> {
                    CapturePanel cp = t.capture(a);
                    String tool = a.word("tool", "pencil", "brush", "eraser");
                    List<Point2D> p = points(a.list("points"));
                    cp.agent(null, () -> {
                        cp.agentStroke(tool.equals("pencil") ? PaintTool.PENCIL : tool.equals("brush") ? PaintTool.BRUSH : PaintTool.ERASER, p,
                                a.color("color", new Color(220, 30, 30)), a.integer("size", 1, 200, 4), a.integer("opacity", 5, 100, 100));
                        return null;
                    });
                    return cp.agentStatus();
                });

        t.add("bucket_fill", "Paint bucket: fill the region around a point (similar colours, 'tolerance' percent) with a colour on the Drawing layer.", false,
                schema(new String[]{"x", "y"}, "capture", CAPTURE, "x", num("Canvas x, 1x px."), "y", num("Canvas y."), "color", color("Default #DC1E1E."),
                        "tolerance", integer("Colour tolerance 0-100 (default 16).")), a -> {
                    CapturePanel cp = t.capture(a);
                    cp.agent(null, () -> {
                        cp.agentFill(a.dbl("x", 0, 100000, 0), a.dbl("y", 0, 100000, 0), a.color("color", new Color(220, 30, 30)), a.integer("tolerance", 0, 100, 16));
                        return null;
                    });
                    return cp.agentStatus();
                });

        Object[] rect = {"x", num("Canvas x of the rectangle, 1x px (see get_layout)."), "y", num(null), "width", num(null), "height", num(null)};
        t.add("erase_region", "Make a rectangle of an image layer (or the Drawing layer) transparent.", false,
                schema(new String[]{"x", "y", "width", "height"}, concat(new Object[]{"capture", CAPTURE, "layer", LAYER}, rect)), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "convert it to an image first (convert_layer_to_image)", Block.Kind.IMAGE);
                    String[] msg = new String[1];
                    cp.agent(b, () -> {
                        msg[0] = cp.agentRegion(b, rectOf(a), false);
                        return null;
                    });
                    return msg[0];
                });

        t.add("crop_layer", "Crop an image layer to a rectangle (what the rectangle selection + Crop does). Use convert_layer_to_image first for text layers.", false,
                schema(new String[]{"x", "y", "width", "height"}, concat(new Object[]{"capture", CAPTURE, "layer", LAYER}, rect)), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "convert it to an image first (convert_layer_to_image)", Block.Kind.IMAGE);
                    String[] msg = new String[1];
                    cp.agent(b, () -> {
                        msg[0] = cp.agentRegion(b, rectOf(a), true);
                        return null;
                    });
                    return msg[0];
                });

        t.add("cut_out_layer_band", "Remove a horizontal or vertical band from an image layer and join what is left (to skip the uninteresting middle of a long screenshot). Coordinates are relative to the layer's top-left corner, in 1x px.", false,
                schema(new String[]{"orientation", "start", "size"}, "capture", CAPTURE, "layer", LAYER,
                        "orientation", enumOf("horizontal = a band of rows (cuts height), vertical = a band of columns.", "horizontal", "vertical"),
                        "start", num("Where the band starts (y for horizontal, x for vertical)."), "size", num("Band thickness.")), a -> {
                    CapturePanel cp = t.capture(a);
                    Block b = t.layerOfKind(cp, a, "convert it to an image first (convert_layer_to_image)", Block.Kind.IMAGE);
                    boolean[] ok = new boolean[1];
                    cp.agent(b, () -> {
                        ok[0] = cp.agentCutBand(b, a.dbl("start", 0, 100000, 0), a.dbl("size", 1, 100000, 1), "horizontal".equals(a.word("orientation", "horizontal", "vertical")));
                        return null;
                    });
                    if (!ok[0]) throw new IllegalArgumentException("Nothing was cut: the band is outside the image or would remove all of it (the Drawing layer cannot be cut).");
                    return t.layerInfo(cp, b, false);
                });
    }

    private static Rectangle2D rectOf(Args a) {
        return new Rectangle2D.Double(a.dbl("x", -100000, 100000, 0), a.dbl("y", -100000, 100000, 0), a.dbl("width", 1, 100000, 1), a.dbl("height", 1, 100000, 1));
    }

    private static List<Point2D> points(List<Object> l) {
        if (l == null || l.isEmpty()) throw new IllegalArgumentException("'points' needs at least one [x, y]");
        if (l.size() > 5000) throw new IllegalArgumentException("at most 5000 points");
        List<Point2D> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof List) || ((List<?>) o).size() != 2 || !(((List<?>) o).get(0) instanceof Number) || !(((List<?>) o).get(1) instanceof Number)) throw new IllegalArgumentException("every point must be [x, y]");
            double x = ((Number) ((List<?>) o).get(0)).doubleValue(), y = ((Number) ((List<?>) o).get(1)).doubleValue();
            if (Double.isNaN(x) || Double.isNaN(y) || Math.abs(x) > 100000 || Math.abs(y) > 100000) throw new IllegalArgumentException("point out of range");
            out.add(new Point2D.Double(x, y));
        }
        return out;
    }
}
