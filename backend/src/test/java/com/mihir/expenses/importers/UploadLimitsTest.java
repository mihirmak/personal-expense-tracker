package com.mihir.expenses.importers;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mihir.expenses.importers.pdf.PdfExtractor;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.junit.jupiter.api.Test;

/** Files we did not write are refused when they are absurdly large, with a message that says what to do. */
class UploadLimitsTest {
    static byte[] pdf(int pages) throws IOException {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) doc.addPage(new PDPage());
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test void aPdfWithTooManyPagesIsRefusedBeforeAnyPageIsRead() throws IOException {
        IOException e = assertThrows(IOException.class, () -> PdfExtractor.extract(pdf(UploadLimits.MAX_PDF_PAGES + 1), null));
        assertTrue(e.getMessage().contains("pages"), e.getMessage());
    }

    @Test void aNormalPdfIsStillRead() throws IOException {
        assertEquals(3, PdfExtractor.extract(pdf(3), null).size());
    }

    @Test void rowLimitHasAClearMessage() {
        assertDoesNotThrow(() -> UploadLimits.requireWithinRowLimit(UploadLimits.MAX_ROWS));
        ImportException e = assertThrows(ImportException.class, () -> UploadLimits.requireWithinRowLimit(UploadLimits.MAX_ROWS + 1L));
        assertEquals(422, e.status());
        assertTrue(e.getMessage().contains("Split it by period"));
    }

    @Test void zipBombLimitsAreApplied() {
        UploadLimits.applyPoiLimits();
        assertEquals(UploadLimits.MAX_ZIP_ENTRY_BYTES, ZipSecureFile.getMaxEntrySize());
        assertEquals(UploadLimits.MAX_ZIP_TEXT_BYTES, ZipSecureFile.getMaxTextSize());
        assertEquals(UploadLimits.MIN_INFLATE_RATIO, ZipSecureFile.getMinInflateRatio());
    }
}
