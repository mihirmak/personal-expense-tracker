package com.mihir.expenses.importers.narration;

import com.mihir.expenses.importers.ParsedRow.Narration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SBI Details text (line breaks already joined without a separator). */
public final class SbiNarrationParser {
    private SbiNarrationParser() {}

    private static final Pattern UPI = Pattern.compile(
            "UPI/(DR|CR)/(\\d{12})/([^/]*)/([^/]*)/([^/]*)/(.*?)(?:\\s*(\\d{13})\\s+AT\\s.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern JRNL = Pattern.compile("(\\d{13})\\s+AT\\s");
    private static final Pattern SBIY = Pattern.compile("(SBIY\\w+)");
    private static final Pattern FAMILY = Pattern.compile("Transfer to Family or \\S+ OF (.+?)(?:\\s+\\d{13}\\b.*|\\s+AT\\s.*)?$", Pattern.CASE_INSENSITIVE);

    /** Joins the bank's hard line breaks (break + leading space, no separator) and collapses spaces. */
    public static String normalize(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("\\s*[\\r\\n]+\\s?", "").replaceAll(" {2,}", " ").trim();
    }

    public static Narration parse(String details, String refColumn) {
        String d = normalize(details);
        String ref = refColumn == null || refColumn.isBlank() || refColumn.trim().equals("-") ? null : refColumn.trim();
        Matcher j = JRNL.matcher(d);
        String journal = j.find() ? j.group(1) : null;

        Matcher u = UPI.matcher(d);
        if (u.find()) {
            String note = u.group(6) == null ? null : u.group(6).trim();
            return new Narration("UPI", ref != null ? ref : journal != null ? journal : u.group(2), u.group(2),
                    blank(u.group(3)), blank(u.group(5)), blank(u.group(4)), blank(note), false, null);
        }
        Matcher s = SBIY.matcher(d);
        String sbiy = s.find() ? s.group(1) : null;
        Matcher f = FAMILY.matcher(d);
        if (f.find())
            return new Narration("YONO_TRF", ref != null ? ref : sbiy != null ? sbiy : journal, null,
                    blank(f.group(1)), null, null, null, false, null);
        String ch = d.contains("NEFT") ? "NEFT" : d.contains("IMPS") ? "IMPS" : d.contains("RTGS") ? "RTGS" : "OTHER";
        return new Narration(ch, ref != null ? ref : sbiy != null ? sbiy : journal, null, null, null, null, null, false, null);
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
