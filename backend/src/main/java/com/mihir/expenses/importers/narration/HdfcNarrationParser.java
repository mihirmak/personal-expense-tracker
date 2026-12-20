package com.mihir.expenses.importers.narration;

import com.mihir.expenses.importers.ParsedRow.Narration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure function: HDFC narration (+ the Chq./Ref.No. column) -> structured fields. */
public final class HdfcNarrationParser {
    private HdfcNarrationParser() {}

    private static final String IFSC = "[A-Z]{4}0[A-Z0-9]{6}";
    private static final Pattern MASKED = Pattern.compile("[*Xx0-9]*\\*+[0-9A-Za-z]*");
    private static final Pattern FD = Pattern.compile("^FD THROUGH MOBILE-(\\d+)(?::(.*))?$");

    public static Narration parse(String narration, String refNo) {
        String n = narration == null ? "" : narration.trim().replaceAll("\\s{2,}", " ");
        String ref = refNo == null ? null : refNo.trim();
        String rrn = null;
        if (ref != null && ref.matches("\\d{12,}")) rrn = ref.substring(ref.length() - 12);

        if (n.startsWith("UPI-")) {
            boolean autopay = n.startsWith("UPI-AUTOPAY-") || n.endsWith("RECURRINGTXN");
            String rrnPat = rrn != null ? Pattern.quote(rrn) : "\\d{12}";
            Matcher m = Pattern.compile("^UPI-(?:AUTOPAY-)?(.*?)-(" + IFSC + ")-(" + rrnPat + ")(?:-(.*))?$").matcher(n);
            if (m.matches()) {
                String left = m.group(1);
                String name = left, vpa = null;
                int at = left.indexOf('@');
                if (at > 0) {
                    int d = left.lastIndexOf('-', at);
                    if (d > 0) {
                        int prev = left.lastIndexOf('-', d - 1);
                        String seg = left.substring(prev + 1, d);
                        if (prev >= 0 && MASKED.matcher(seg).matches()) d = prev;
                        name = left.substring(0, d);
                        vpa = left.substring(d + 1);
                    } else { name = null; vpa = left; }
                }
                String note = m.group(4);
                return new Narration(autopay ? "UPI_AUTOPAY" : "UPI", ref, m.group(3), clean(name), vpa,
                        m.group(2), note == null || note.isBlank() ? null : note.trim(), autopay, null);
            }
            return new Narration(autopay ? "UPI_AUTOPAY" : "UPI", ref, rrn, null, null, null, null, autopay, null);
        }
        if (n.startsWith("IB BILLPAY DR-")) {
            String rest = n.substring("IB BILLPAY DR-".length());
            int d = rest.lastIndexOf('-');
            return new Narration("BILLPAY", ref, null, clean(d > 0 ? rest.substring(0, d) : rest), null, null, null, false, null);
        }
        Matcher fd = FD.matcher(n);
        if (fd.matches())
            return new Narration("FD", ref, null, clean(fd.group(2)), null, null, null, false, fd.group(1));
        if (n.startsWith("ACH C-")) {
            String rest = n.substring("ACH C-".length()).trim();
            int d = rest.lastIndexOf('-');
            return new Narration("ACH", ref, null, clean(d > 0 ? rest.substring(0, d) : rest), null, null, null, false, null);
        }
        if (n.startsWith("NEFT CR-") || n.startsWith("NEFT DR-") || n.startsWith("IMPS-") || n.startsWith("RTGS")) {
            String[] p = n.split("-");
            String ch = n.startsWith("NEFT") ? "NEFT" : n.startsWith("IMPS") ? "IMPS" : "RTGS";
            String ifsc = p.length > 1 && p[1].matches(IFSC) ? p[1] : null;
            String sender = p.length > 2 ? p[2] : null;
            return new Narration(ch, ref, null, clean(sender), null, ifsc, null, false, null);
        }
        return new Narration("OTHER", ref, rrn, null, null, null, null, false, null);
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.trim().replaceAll("\\s{2,}", " ");
        return t.isEmpty() ? null : t;
    }
}
