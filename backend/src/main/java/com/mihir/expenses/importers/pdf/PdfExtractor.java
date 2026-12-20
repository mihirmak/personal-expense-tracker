package com.mihir.expenses.importers.pdf;

import com.mihir.expenses.importers.UploadLimits;
import com.mihir.expenses.importers.pdf.PdfPage.Box;
import com.mihir.expenses.importers.pdf.PdfPage.Glyph;
import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/**
 * The only class that touches PDFBox: loads the PDF (decrypting it in memory when a password is given)
 * and returns, per page, every drawn character and every drawn rectangle in top-left-origin points.
 * Throws {@link org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException} for a missing or wrong password.
 */
public final class PdfExtractor {
    private PdfExtractor() {}

    public static List<PdfPage> extract(byte[] bytes, String password) throws IOException {
        try (PDDocument doc = Loader.loadPDF(bytes, password == null ? "" : password)) {
            if (doc.getNumberOfPages() > UploadLimits.MAX_PDF_PAGES)
                throw new IOException("the PDF has " + doc.getNumberOfPages() + " pages; at most " + UploadLimits.MAX_PDF_PAGES + " are accepted");
            List<PdfPage> out = new ArrayList<>();
            GlyphCollector text = new GlyphCollector();
            for (int i = 0; i < doc.getNumberOfPages(); i++) {
                PDPage page = doc.getPage(i);
                PDRectangle crop = page.getCropBox();
                text.glyphs = new ArrayList<>();
                text.setStartPage(i + 1);
                text.setEndPage(i + 1);
                text.getText(doc);
                BoxCollector boxes = new BoxCollector(page, crop);
                boxes.processPage(page);
                out.add(new PdfPage(crop.getWidth(), crop.getHeight(), text.glyphs, boxes.boxes));
            }
            return out;
        }
    }

    /** Records each glyph as PDFBox positions it (space glyphs included) instead of building text. */
    private static final class GlyphCollector extends PDFTextStripper {
        List<Glyph> glyphs = new ArrayList<>();

        GlyphCollector() throws IOException { super(); }

        @Override
        protected void processTextPosition(TextPosition t) {
            String u = t.getUnicode();
            if (u == null || u.isEmpty()) return;
            float size = t.getFontSizeInPt();
            if (size <= 0) size = t.getHeightDir() * 1.5f;
            float x0 = t.getXDirAdj();
            glyphs.add(new Glyph(x0, x0 + t.getWidthDirAdj(), t.getYDirAdj(), size, u));
        }
    }

    /** Collects axis-aligned rectangles from painted paths ("re" operators or four-sided closed paths). */
    private static final class BoxCollector extends PDFGraphicsStreamEngine {
        final List<Box> boxes = new ArrayList<>();
        private final List<List<Point2D>> path = new ArrayList<>();
        private final float left, upper;

        BoxCollector(PDPage page, PDRectangle crop) {
            super(page);
            this.left = crop.getLowerLeftX();
            this.upper = crop.getUpperRightY();
        }

        @Override public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            path.add(new ArrayList<>(List.of(p0, p1, p2, p3)));
        }
        @Override public void moveTo(float x, float y) { path.add(new ArrayList<>(List.of(new Point2D.Float(x, y)))); }
        @Override public void lineTo(float x, float y) {
            if (path.isEmpty()) path.add(new ArrayList<>());
            path.get(path.size() - 1).add(new Point2D.Float(x, y));
        }
        @Override public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            lineTo(x3, y3);   // a curved subpath is never axis-aligned, so it is rejected in paint()
            path.get(path.size() - 1).add(new Point2D.Float(Float.NaN, Float.NaN));
        }
        @Override public Point2D getCurrentPoint() {
            if (path.isEmpty() || path.get(path.size() - 1).isEmpty()) return new Point2D.Float(0, 0);
            List<Point2D> l = path.get(path.size() - 1);
            return l.get(l.size() - 1);
        }
        @Override public void closePath() {}
        @Override public void endPath() { path.clear(); }
        @Override public void clip(int windingRule) {}
        @Override public void strokePath() { paint(); }
        @Override public void fillPath(int windingRule) { paint(); }
        @Override public void fillAndStrokePath(int windingRule) { paint(); }
        @Override public void drawImage(PDImage pdImage) {}
        @Override public void shadingFill(COSName shadingName) {}

        private void paint() {
            for (List<Point2D> sub : path) {
                if (sub.size() < 4 || sub.size() > 5) continue;
                float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                for (Point2D p : sub) {
                    float x = (float) p.getX(), y = (float) p.getY();
                    minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y);
                }
                boolean rect = true;
                for (Point2D p : sub) {
                    float x = (float) p.getX(), y = (float) p.getY();
                    boolean onX = Math.abs(x - minX) < 0.05f || Math.abs(x - maxX) < 0.05f;
                    boolean onY = Math.abs(y - minY) < 0.05f || Math.abs(y - maxY) < 0.05f;
                    if (!onX || !onY) rect = false;   // NaN (curves) fails here too
                }
                if (rect) boxes.add(new Box(minX - left, upper - maxY, maxX - left, upper - minY));
            }
            path.clear();
        }
    }
}
