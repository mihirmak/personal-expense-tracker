package com.mihir.expenses.importers.pdf;

import com.mihir.expenses.importers.ImportException;
import com.mihir.expenses.importers.Money;
import com.mihir.expenses.importers.excel.CardXlsParser;
import com.mihir.expenses.importers.pdf.PdfPage.Glyph;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * ICICI Bank credit-card statement PDF (Sapphiro and other variants).
 *
 * The statement is consolidated: one summary (previous balance, purchases, payments, total due) covers every card on
 * the account, and the transaction table has one block per card ("4000XXXXXXXX1111", then "5100XXXXXXXX2222"...).
 * The bill is paid once for the lot, and the payment credit is printed under whichever card block it was posted to.
 * So the whole statement is imported as ONE card account (named after the first card) and rows of the other cards
 * carry the card in their "cardholder" field (••2222).
 *
 * The PDF's text layer cannot be trusted for the transaction amounts (the font's digit mapping is broken: the text
 * says 507.50 where the page shows 609.00), so the pages are rendered and read with Tesseract OCR. Nothing is taken on
 * trust: the importer's own checks compare the parsed rows with the statement summary and block the commit on any
 * difference. The total due is computed from the summary (OCR often misreads the rupee sign in front of it).
 */
public class IciciCardPdfParser {
    private static final Pattern MONEY = Pattern.compile("(\\d[\\d,]*\\.\\d{2})( ?CR)?");
    /** A card block heading. Promo banners next to the table make OCR put stray words before it, so it is searched for, not matched whole. */
    private static final Pattern CARD_LINE = Pattern.compile("(\\d{4}[Xx]{8}\\d{4})");
    /** A transaction starts at its date + serial number, wherever on the OCR line that is. */
    private static final Pattern DATE_START = Pattern.compile("\\d{2}/\\d{2}/\\d{4}\\s+\\d{8,}");
    /** date, serial number, description, optional reward points ("12" or "(0)"), amount, optional CR */
    private static final Pattern ROW = Pattern.compile(
            "^(\\d{2}/\\d{2}/\\d{4})\\s+(\\d{8,})\\s+(.+?)\\s+(?:\\(?(\\d+)\\)?\\s+)?(\\d[\\d,]*\\.\\d{2})( ?CR)?$");
    /** "Statement period : September 16, 2026 to October 15, 2026"; the heading is optional because OCR sometimes garbles it. */
    private static final Pattern PERIOD = Pattern.compile(
            "([A-Za-z]{3,9})\\.?\\s+(\\d{1,2})\\s*,?\\s+(\\d{4})\\s+(?:to|TO|To|-)\\s+([A-Za-z]{3,9})\\.?\\s+(\\d{1,2})\\s*,?\\s+(\\d{4})");
    private static final Pattern DUE = Pattern.compile(
            "PAYMENT\\s+DUE\\s+DATE.{0,200}?([A-Z][a-z]+ \\d{1,2}, \\d{4})", Pattern.DOTALL);
    private static final DateTimeFormatter LONG = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter ROW_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final int OCR_DPI = 250;
    private static final int MAX_PAGES = 6;

    /** The text layer is fine for recognising the issuer; only the amounts are scrambled. */
    public boolean supports(List<PdfPage> pages) {
        if (pages.isEmpty()) return false;
        StringBuilder sb = new StringBuilder();
        for (List<Glyph> line : PdfLayout.lines(pages.get(0).glyphs()))
            for (Glyph g : line) if (!g.isSpace()) sb.append(g.text());
        String s = sb.toString().toLowerCase(Locale.ROOT);
        return s.contains("creditcardstatement") && s.contains("icicibank");
    }

    /** Renders the pages that can hold transactions and OCRs them, then parses the text. */
    public CardXlsParser.Statement parse(byte[] pdf, String password) throws IOException {
        List<String> texts = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf, password == null ? "" : password)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 0; i < Math.min(doc.getNumberOfPages(), MAX_PAGES); i++) {
                String t = ocr(renderer.renderImageWithDPI(i, OCR_DPI), 6);
                if (i == 0 && !PERIOD.matcher(t).find()) {      // page 1 must carry the period: retry with other settings before giving up
                    for (int[] alt : new int[][]{{OCR_DPI, 4}, {OCR_DPI, 3}, {300, 6}, {300, 4}}) {
                        String t2 = ocr(renderer.renderImageWithDPI(0, alt[0]), alt[1]);
                        if (PERIOD.matcher(t2).find()) { t = t2; break; }
                        if (t2.length() > t.length()) t = t2;
                    }
                }
                // the pages after the transactions are offers and terms: stop at the first page without rows or a card block
                if (i > 0 && !hasTransactions(t)) break;
                texts.add(t);
            }
        }
        return parseText(texts);
    }

    private static LocalDate longDate(String month, String day, String year) {
        String m = month.substring(0, 1).toUpperCase(Locale.ROOT) + month.substring(1).toLowerCase(Locale.ROOT);
        for (DateTimeFormatter f : new DateTimeFormatter[]{LONG, DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)}) {
            try { return LocalDate.parse(m + " " + Integer.parseInt(day) + ", " + year, f); } catch (RuntimeException ignored) { }
        }
        throw new ImportException(422, "ICICI statement: could not read the date " + month + " " + day + ", " + year + ".");
    }

    private static boolean hasTransactions(String text) {
        for (String l : text.split("\\R")) {
            String t = l.trim();
            if (CARD_LINE.matcher(t.replace(" ", "")).find() || DATE_START.matcher(t).find()) return true;
        }
        return false;
    }

    /** Pure text step (page 1 first); unit-testable without Tesseract. */
    public CardXlsParser.Statement parseText(List<String> pageTexts) {
        if (pageTexts.isEmpty()) throw new ImportException(422, "ICICI statement: no pages could be read.");
        String first = pageTexts.get(0);
        CardXlsParser.Statement st = new CardXlsParser.Statement();

        Matcher period = PERIOD.matcher(first);
        if (!period.find()) throw new ImportException(422, "ICICI statement: statement period not found (OCR could not read the page). OCR read: "
                + first.replaceAll("\\s+", " ").trim().substring(0, Math.min(300, first.replaceAll("\\s+", " ").trim().length())));
        st.statementDate = longDate(period.group(4), period.group(5), period.group(6));
        Matcher due = DUE.matcher(first);
        st.dueDate = due.find() ? LocalDate.parse(due.group(1), LONG) : null;

        List<String> lines = new ArrayList<>();
        for (String l : first.split("\\R")) lines.add(l.trim());

        // summary: the line under the headings that carries Previous / Purchases / Cash advances / Payments (the total due may share it)
        long[] sum = null; boolean[] cr = null; String[] summaryTokens = null;
        for (int i = 0; i < lines.size() && sum == null; i++) {
            if (!lines.get(i).toLowerCase(Locale.ROOT).contains("previous balance")) continue;
            for (int k = i; k < Math.min(lines.size(), i + 4); k++) {
                List<String> tok = new ArrayList<>(); List<Boolean> crs = new ArrayList<>();
                Matcher m = MONEY.matcher(lines.get(k));
                while (m.find()) { tok.add(m.group(1)); crs.add(m.group(2) != null); }
                if (tok.size() >= 4) {
                    int n = tok.size();
                    summaryTokens = tok.subList(n - 4, n).toArray(new String[0]);
                    sum = new long[4]; cr = new boolean[4];
                    for (int j = 0; j < 4; j++) { sum[j] = Money.parse(tok.get(n - 4 + j)); cr[j] = crs.get(n - 4 + j); }
                    break;
                }
            }
        }
        if (sum == null) throw new ImportException(422, "ICICI statement: the summary line (previous balance, purchases, payments) could not be read.");
        // provisional values; reconcile() fixes OCR reading the rupee sign as a leading digit once the rows are known
        st.openingPaise = cr[0] ? -sum[0] : sum[0];
        st.purchasesPaise = sum[1] + sum[2];          // purchases / charges + cash advances
        st.creditsPaise = sum[3];
        st.financePaise = 0;                          // interest and fees are listed as rows and are part of "Purchases / Charges"

        for (int i = 0; i < lines.size(); i++) {      // "Credit Limit ..." heading, values on the next line
            if (!lines.get(i).toLowerCase(Locale.ROOT).startsWith("credit limit")) continue;
            for (int k = i + 1; k < Math.min(lines.size(), i + 3) && st.creditLimitPaise == null; k++) {
                Matcher m = MONEY.matcher(lines.get(k));
                if (m.find()) st.creditLimitPaise = Money.parse(m.group(1));
            }
            break;
        }

        String primary = null, card = null;
        int pageNo = 0;
        for (String text : pageTexts) {
            pageNo++;
            for (String raw : text.split("\\R")) {
                String line = raw.trim();
                Matcher cm = CARD_LINE.matcher(line.replace(" ", ""));
                if (cm.find() && !DATE_START.matcher(line).find()) {
                    String masked = cm.group(1).toUpperCase(Locale.ROOT);
                    card = masked.substring(masked.length() - 4);
                    if (primary == null) { primary = card; st.cardMasked = masked; st.last4 = card; }
                    continue;
                }
                Matcher start = DATE_START.matcher(line);
                if (!start.find()) continue;
                line = line.substring(start.start());   // drop banner text OCR put in front of the date
                Matcher m = ROW.matcher(line);
                if (!m.matches())
                    throw new ImportException(422, "ICICI statement page " + pageNo + ": could not read the transaction line \"" + line + "\".");
                if (card == null)
                    throw new ImportException(422, "ICICI statement page " + pageNo + ": a transaction appears before any card number.");
                String holder = card.equals(primary) ? "" : "••" + card;
                st.rows.add(new CardXlsParser.CardRow(LocalDate.parse(m.group(1), ROW_DATE), "", m.group(3).trim(),
                        Money.parse(m.group(5)), m.group(6) == null ? "debit" : "credit", holder));
            }
        }
        if (st.last4 == null) throw new ImportException(422, "ICICI statement: card number not found.");
        reconcile(st, summaryTokens, cr[0], first);
        st.totalDuePaise = st.calcDuePaise();         // see class comment
        return st;
    }

    /**
     * The summary amounts are printed as "₹0.00", and OCR often reads the rupee sign as a digit ("20.00", "3581.00 CR").
     * The transaction rows carry no ₹, so they are the reference: for each summary figure, take the reading
     * (as read, or without its first digit) that agrees with the rows. The opening balance has no such row; it is
     * the reading for which the resulting total due also appears on the page (the total amount due is printed there).
     */
    private static void reconcile(CardXlsParser.Statement st, String[] tok, boolean openingCr, String pageText) {
        long rowDebit = 0, rowCredit = 0;
        for (CardXlsParser.CardRow r : st.rows) {
            if ("credit".equals(r.direction)) rowCredit += r.amountPaise; else rowDebit += r.amountPaise;
        }
        List<Long> purchases = readings(tok[1]), cash = readings(tok[2]);
        outer:
        for (long a : purchases) for (long b : cash) if (Math.abs(a + b - rowDebit) <= 100) { st.purchasesPaise = a + b; break outer; }
        for (long c : readings(tok[3])) if (Math.abs(c - rowCredit) <= 100) { st.creditsPaise = c; break; }

        Set<Long> onPage = new HashSet<>();
        Matcher m = MONEY.matcher(pageText);
        while (m.find()) onPage.addAll(readings(m.group(1)));
        for (long o : readings(tok[0])) {
            long opening = openingCr ? -o : o;
            long due = opening - st.creditsPaise + st.purchasesPaise;
            if (due != 0 && onPage.contains(Math.abs(due))) { st.openingPaise = opening; return; }
        }
    }

    /** The amount as OCR read it, then (if it has two or more digits) without its first digit, which may be a misread ₹. */
    private static List<Long> readings(String token) {
        List<Long> out = new ArrayList<>();
        out.add(Money.parse(token));
        String t = token.replace(",", "");
        int dot = t.indexOf('.');
        if (dot >= 2) out.add(Money.parse(t.substring(1)));
        return out;
    }

    // ------------------------------------------------------------------ OCR

    static String ocr(BufferedImage img, int psm) throws IOException {
        Path png = Files.createTempFile("icici-page", ".png");
        try {
            ImageIO.write(img, "png", png.toFile());
            Process p = new ProcessBuilder(tesseract(), png.toString(), "stdout", "--psm", String.valueOf(psm))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(90, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new ImportException(422, "Tesseract timed out reading the statement."); }
            if (p.exitValue() != 0) throw new ImportException(422, "Tesseract failed reading the statement (exit " + p.exitValue() + ").");
            return new String(out, StandardCharsets.UTF_8);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ImportException(422, "Reading the statement was interrupted.");
        } finally {
            Files.deleteIfExists(png);
        }
    }

    /** True when the Tesseract binary can be found (shown in the status line so a missing install is seen before the first ICICI upload). */
    public static boolean tesseractAvailable() {
        return findTesseract() != null;
    }

    private static String tesseract() {
        String found = findTesseract();
        if (found == null) throw new ImportException(422, "ICICI statements are read with OCR, which needs Tesseract. Install it with: brew install tesseract");
        return found;
    }

    private static String findTesseract() {
        List<String> dirs = new ArrayList<>(List.of("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin"));
        String path = System.getenv("PATH");
        if (path != null) for (String d : path.split(File.pathSeparator)) dirs.add(d);
        for (String d : dirs) {
            File f = new File(d, "tesseract");
            if (f.canExecute()) return f.getPath();
        }
        return null;
    }
}
