package com.mihir.expenses;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mihir.expenses.importers.*;
import com.mihir.expenses.importers.pdf.*;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

/** A synthetic page laid out like HDFC's net-banking PDF (never a real statement). */
class PdfParsersTest {

    static final float H = 842, SIZE = 6, CHAR = 3.6f;   // Courier: every glyph is 0.6 em wide
    static final float[] COLS = {20, 60, 260, 360, 410, 460, 520, 580};

    record Text(float x, float baseline, String s) {}
    record Rect(float x0, float top, float x1, float bottom) {}

    /** Page content: header, a ruled table (with HDFC's row outlines), a summary block. */
    static void layout(List<Text> texts, List<Rect> rects) {
        texts.add(new Text(300, 100, "Account number"));
        texts.add(new Text(360, 99, ": 50100000008491"));        // value sits ~1pt off the label's baseline
        texts.add(new Text(450, 99, "PRIME POTENTIAL"));
        texts.add(new Text(40, 110, "Statement From : 01/11/26    TO : 30/11/26"));
        float top = 130;
        top = row(texts, rects, top, List.of("Date"), List.of("Narration"), List.of("Chq. / Ref No."), List.of("Value Date"),
                List.of("Withdrawal"), List.of("Deposit"), List.of("Closing Balance*"));
        top = row(texts, rects, top, List.of("01/11/2026"),
                List.of("UPI-ABC STORE-abcstore@okaxis-UTIB000", "0553-123456789012-UPI"),   // wraps mid-token
                List.of("123456789012"), List.of("01/11/2026"), List.of("29.10"), List.of("0.00"), List.of("9,970.90"));
        top = row(texts, rects, top, List.of("02/11/2026"),
                List.of("NEFT CR-CITI0000004-ACME TECHNOLOGY", " SERVICES I P L-ASHA-CITIN52026110212345678"),   // wraps at a space
                List.of("CITIN52026110212345678"), List.of("02/11/2026"), List.of("0.00"), List.of("1,00,000.00"), List.of("1,09,970.90"));
        texts.add(new Text(60, top + 12, "STATEMENT SUMMARY :-"));
        String[] labels = {"Opening Balance", "Dr Count", "Cr Count", "Debits", "Credits", "Closing Balance"};
        String[] values = {"10,000.00", "1", "1", "29.10", "100,000.00", "109,970.90"};
        for (int i = 0; i < 6; i++) {
            texts.add(new Text(60 + i * 85, top + 22, labels[i]));
            texts.add(new Text(60 + i * 85, top + 30, values[i]));
        }
    }

    @SafeVarargs
    static float row(List<Text> texts, List<Rect> rects, float top, List<String>... cells) {
        int lines = cells[1].size();
        float bottom = top + 4 + lines * 8;
        rects.add(new Rect(COLS[0], top, COLS[7], bottom));   // row outline, enclosing the 7 cells
        for (int c = 0; c < 7; c++) {
            rects.add(new Rect(COLS[c], top, COLS[c + 1], bottom));
            for (int l = 0; l < cells[c].size(); l++) texts.add(new Text(COLS[c] + 2, top + 8 + l * 8, cells[c].get(l)));
        }
        return bottom;
    }

    static PdfPage page() {
        List<Text> texts = new ArrayList<>();
        List<Rect> rects = new ArrayList<>();
        layout(texts, rects);
        List<PdfPage.Glyph> glyphs = new ArrayList<>();
        for (Text t : texts)
            for (int i = 0; i < t.s().length(); i++) {
                float x = t.x() + i * CHAR;
                glyphs.add(new PdfPage.Glyph(x, x + CHAR, t.baseline(), SIZE, String.valueOf(t.s().charAt(i))));
            }
        List<PdfPage.Box> boxes = new ArrayList<>();
        for (Rect r : rects) boxes.add(new PdfPage.Box(r.x0(), r.top(), r.x1(), r.bottom()));
        return new PdfPage(595, H, glyphs, boxes);
    }

    static byte[] pdf(String password) throws Exception {
        List<Text> texts = new ArrayList<>();
        List<Rect> rects = new ArrayList<>();
        layout(texts, rects);
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDType1Font courier = new PDType1Font(Standard14Fonts.FontName.COURIER);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setLineWidth(0.5f);
                for (Rect r : rects) cs.addRect(r.x0(), H - r.bottom(), r.x1() - r.x0(), r.bottom() - r.top());
                cs.stroke();
                for (Text t : texts) {
                    cs.beginText();
                    cs.setFont(courier, SIZE);
                    cs.newLineAtOffset(t.x(), H - t.baseline());
                    cs.showText(t.s());
                    cs.endText();
                }
            }
            if (password != null) {
                StandardProtectionPolicy p = new StandardProtectionPolicy("owner-" + password, password, new AccessPermission());
                p.setEncryptionKeyLength(256);
                doc.protect(p);
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    static void assertParsed(ParsedStatement st) {
        assertThat(st.bank()).isEqualTo("HDFC");
        assertThat(st.format()).isEqualTo("pdf");
        assertThat(st.accountNumber()).isEqualTo("50100000008491");
        assertThat(st.periodFrom()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(st.periodTo()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(st.rows()).hasSize(2);

        ParsedRow upi = st.rows().get(0);
        assertThat(upi.rawDescription()).isEqualTo("UPI-ABC STORE-abcstore@okaxis-UTIB0000553-123456789012-UPI");
        assertThat(upi.direction()).isEqualTo("debit");
        assertThat(upi.amountPaise()).isEqualTo(2910L);          // the 0.00 deposit is treated as empty
        assertThat(upi.balanceAfterPaise()).isEqualTo(997090L);
        assertThat(upi.channel()).isEqualTo("UPI");
        assertThat(upi.counterpartyName()).isEqualTo("ABC STORE");
        assertThat(upi.counterpartyBankIfsc()).isEqualTo("UTIB0000553");

        ParsedRow neft = st.rows().get(1);
        assertThat(neft.rawDescription()).isEqualTo("NEFT CR-CITI0000004-ACME TECHNOLOGY SERVICES I P L-ASHA-CITIN52026110212345678");
        assertThat(neft.direction()).isEqualTo("credit");
        assertThat(neft.amountPaise()).isEqualTo(10000000L);
        assertThat(neft.bankRef()).isEqualTo("CITIN52026110212345678");
        assertThat(neft.counterpartyName()).isEqualTo("ACME TECHNOLOGY SERVICES I P L");

        assertThat(List.of(st.openingPaise(), st.closingPaise(), st.debitsPaise(), st.creditsPaise()))
                .containsExactly(1000000L, 10997090L, 2910L, 10000000L);
        assertThat(List.of(st.drCount(), st.crCount())).containsExactly(1, 1);
        assertThat(StatementValidator.allOk(StatementValidator.validate(st))).isTrue();
    }

    @Test void hdfcPdfLayout() {
        List<PdfPage> pages = List.of(page());
        assertThat(new HdfcPdfParser().supports(pages)).isTrue();
        assertParsed(new HdfcPdfParser().parse(pages));
    }

    @Test void hdfcPdfThroughPdfBox() throws Exception {
        assertParsed(new HdfcPdfParser().parse(PdfExtractor.extract(pdf(null), null)));
    }

    @Test void passwordProtectedPdf() throws Exception {
        byte[] locked = pdf("secret1");
        assertThatThrownBy(() -> PdfExtractor.extract(locked, null)).isInstanceOf(InvalidPasswordException.class);
        assertThatThrownBy(() -> PdfExtractor.extract(locked, "wrong")).isInstanceOf(InvalidPasswordException.class);
        assertParsed(new HdfcPdfParser().parse(PdfExtractor.extract(locked, "secret1")));
    }

    @Test void excelAndPdfRefsGiveTheSameKey() {
        ParsedRow xls = new ParsedRow(LocalDate.of(2026, 12, 2), null, 1200, "debit", 26066978, "x", "0000670227147014",
                "UPI", null, null, null, null, null, false, null);
        ParsedRow pdf = new ParsedRow(LocalDate.of(2026, 12, 2), null, 1200, "debit", 26066978, "y", "670227147014",
                "UPI", null, null, null, null, null, false, null);
        assertThat(DedupeKeys.of(2, xls)).isEqualTo(DedupeKeys.of(2, pdf));

        // interest credit: "000000000000000" in Excel, blank in the PDF; both mean "no ref", so the date is used
        ParsedRow zeros = new ParsedRow(LocalDate.of(2025, 7, 1), null, 156200, "credit", 47599933, "x", "000000000000000",
                "OTHER", null, null, null, null, null, false, null);
        ParsedRow blank = new ParsedRow(LocalDate.of(2025, 7, 1), null, 156200, "credit", 47599933, "y", null,
                "OTHER", null, null, null, null, null, false, null);
        assertThat(DedupeKeys.of(2, zeros)).isEqualTo(DedupeKeys.of(2, blank));

        // non-numeric refs are compared as they are
        assertThat(DedupeKeys.normalizeRef(" CITIN0001 ")).isEqualTo("CITIN0001");
    }
}
