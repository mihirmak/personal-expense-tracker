package com.mihir.expenses.importers.pdf;

import java.util.List;

/**
 * What a PDF parser needs from one page: every drawn character and every drawn rectangle,
 * in points with the origin at the top-left (y grows downwards). Kept free of PDFBox types
 * so the parsers are plain Java and testable without a PDF.
 */
public record PdfPage(float width, float height, List<Glyph> glyphs, List<Box> boxes) {

    /** One drawn character; {@code baseline} is the y of its baseline, {@code size} roughly its font height. */
    public record Glyph(float x0, float x1, float baseline, float size, String text) {
        public float centerX() { return (x0 + x1) / 2; }
        public float centerY() { return baseline - size / 3; }
        public boolean isSpace() { return text.isBlank(); }
    }

    /** A rectangle (stroked or filled), e.g. one table cell. */
    public record Box(float x0, float top, float x1, float bottom) {
        public float width() { return x1 - x0; }
        public boolean contains(float x, float y) { return x >= x0 && x < x1 && y >= top && y < bottom; }
        public boolean encloses(Box o) {
            return o != this && x0 <= o.x0 + 0.1f && x1 >= o.x1 - 0.1f && top <= o.top + 0.1f && bottom >= o.bottom - 0.1f;
        }
    }
}
