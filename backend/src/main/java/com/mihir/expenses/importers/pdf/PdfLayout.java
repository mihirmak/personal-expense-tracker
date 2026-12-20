package com.mihir.expenses.importers.pdf;

import com.mihir.expenses.importers.pdf.PdfPage.Box;
import com.mihir.expenses.importers.pdf.PdfPage.Glyph;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Layout helpers shared by PDF parsers: table rows from drawn cell boxes, and plain text lines. */
public final class PdfLayout {
    private PdfLayout() {}

    /** Glyphs whose baselines are this close are on the same line. */
    private static final float SAME_LINE = 0.5f;

    /**
     * Rows of a ruled table, top to bottom. A row is a horizontal band of boxes sharing top and bottom
     * edges; a box that encloses other boxes in its band (a row outline) is dropped, and only bands with
     * exactly {@code columns} cells are kept. Each cell's text is its glyphs read line by line, joined
     * without a separator: the bank wraps at a fixed width, so a space at a wrap point is itself a glyph.
     */
    public static List<List<String>> tableRows(PdfPage page, int columns) {
        Map<String, List<Box>> bands = new LinkedHashMap<>();
        for (Box b : page.boxes()) {
            if (b.width() < 1 || b.bottom() - b.top() < 1) continue;   // hairlines
            bands.computeIfAbsent(Math.round(b.top() * 2) + ":" + Math.round(b.bottom() * 2), k -> new ArrayList<>()).add(b);
        }
        List<List<Box>> rows = new ArrayList<>();
        for (List<Box> band : bands.values()) {
            List<Box> cells = new ArrayList<>();
            for (Box b : band) {
                boolean outline = false, dup = false;
                for (Box o : band) if (b.encloses(o) && !o.encloses(b)) outline = true;
                for (Box k : cells) if (k.encloses(b) && b.encloses(k)) dup = true;   // same box stroked and filled
                if (!outline && !dup) cells.add(b);
            }
            if (cells.size() != columns) continue;
            cells.sort(Comparator.comparingDouble(Box::x0));
            rows.add(cells);
        }
        rows.sort(Comparator.comparingDouble(r -> r.get(0).top()));

        List<List<String>> out = new ArrayList<>();
        for (List<Box> cells : rows) {
            List<String> texts = new ArrayList<>();
            for (Box cell : cells) {
                List<Glyph> in = new ArrayList<>();
                for (Glyph g : page.glyphs()) if (cell.contains(g.centerX(), g.centerY())) in.add(g);
                StringBuilder sb = new StringBuilder();
                for (List<Glyph> line : lines(in)) for (Glyph g : line) sb.append(g.text());
                texts.add(sb.toString());
            }
            out.add(texts);
        }
        return out;
    }

    /**
     * Text lines of the page (or of the glyphs given), top to bottom. Where two neighbouring glyphs
     * are visibly apart but no space glyph was drawn between them (columns in the header and summary),
     * a space is inserted.
     */
    public static List<String> textLines(List<Glyph> glyphs) {
        List<String> out = new ArrayList<>();
        for (List<Glyph> line : lines(glyphs)) {
            StringBuilder sb = new StringBuilder();
            Glyph prev = null;
            for (Glyph g : line) {
                if (prev != null && !prev.isSpace() && !g.isSpace() && g.x0() - prev.x1() > Math.max(prev.size(), g.size()) * 0.3f)
                    sb.append(' ');
                sb.append(g.text());
                prev = g;
            }
            out.add(sb.toString().replaceAll("\\s+", " ").trim());
        }
        return out;
    }

    /**
     * Text printed to the right of a label, for "Label : value" pairs whose value sits a little above or below
     * the label's baseline (HDFC's header does this). Returns the first run of text after the label, up to a
     * wide gap, or null when the label is not on the page.
     */
    public static String rightOf(List<Glyph> glyphs, Pattern label) {
        for (List<Glyph> line : lines(glyphs)) {
            StringBuilder raw = new StringBuilder();
            List<Glyph> at = new ArrayList<>();
            for (Glyph g : line) for (int k = 0; k < g.text().length(); k++) { raw.append(g.text().charAt(k)); at.add(g); }
            Matcher m = label.matcher(raw);
            if (!m.find()) continue;
            Glyph end = at.get(m.end() - 1);
            List<Glyph> right = new ArrayList<>();
            for (Glyph g : glyphs)
                if (g.x0() >= end.x1() - 0.1f && Math.abs(g.baseline() - end.baseline()) <= 2.5f) right.add(g);
            right.sort(Comparator.comparingDouble(Glyph::x0));
            List<Glyph> run = new ArrayList<>();
            float lastEnd = end.x1();
            for (Glyph g : right) {
                if (!g.isSpace() && g.x0() - lastEnd > g.size() * 3) break;   // next column
                run.add(g);
                if (!g.isSpace()) lastEnd = g.x1();
            }
            StringBuilder sb = new StringBuilder();
            for (Glyph g : run) sb.append(g.text());
            return sb.toString().trim();
        }
        return null;
    }

    /** Group glyphs into lines by baseline, each line sorted left to right. */
    static List<List<Glyph>> lines(List<Glyph> glyphs) {
        List<Glyph> sorted = new ArrayList<>(glyphs);
        sorted.sort(Comparator.comparingDouble(Glyph::baseline));
        List<List<Glyph>> lines = new ArrayList<>();
        List<Glyph> cur = null;
        float base = 0;
        for (Glyph g : sorted) {
            if (cur == null || g.baseline() - base > SAME_LINE) {
                cur = new ArrayList<>();
                lines.add(cur);
                base = g.baseline();
            }
            cur.add(g);
        }
        for (List<Glyph> l : lines) l.sort(Comparator.comparingDouble(Glyph::x0));
        return lines;
    }
}
