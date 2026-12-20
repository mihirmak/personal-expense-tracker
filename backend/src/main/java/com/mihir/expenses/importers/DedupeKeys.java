package com.mihir.expenses.importers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class DedupeKeys {
    private DedupeKeys() {}

    /**
     * sha256(account | direction | amount | balance | bank_ref), plus the date only when there is no ref, plus the
     * normalized narration for banks that pass one in {@link #narrationFor}. For HDFC the description is deliberately
     * excluded: it differs between the PDF and Excel exports.
     * A numeric ref is compared without leading zeros: HDFC's Excel export prints a UPI ref as
     * {@code 0000} + RRN while its PDF prints the bare 12-digit RRN.
     */
    public static String of(long accountId, ParsedRow r) {
        return of(accountId, r, null);
    }

    /** As {@link #of(long, ParsedRow)}; a non-null {@code narration} (see {@link #narrationFor}) is part of the key. */
    public static String of(long accountId, ParsedRow r, String narration) {
        return of(accountId, r.direction(), r.amountPaise(), r.balanceAfterPaise(), r.bankRef(), String.valueOf(r.txnDate()), narration);
    }

    /** Same key from stored values (txnDate as yyyy-MM-dd); used at commit time and by the migrations. */
    public static String of(long accountId, String direction, long amountPaise, long balanceAfterPaise, String bankRef, String txnDate) {
        return of(accountId, direction, amountPaise, balanceAfterPaise, bankRef, txnDate, null);
    }

    public static String of(long accountId, String direction, long amountPaise, long balanceAfterPaise, String bankRef, String txnDate,
                            String narration) {
        return of(accountId, direction, amountPaise, (Long) balanceAfterPaise, bankRef, txnDate, narration);
    }

    /**
     * As above for a line whose statement has no running balance (null): the balance part of the key is empty.
     * For a line that has one, the key is byte-for-byte what it has always been, so existing rows still dedupe.
     */
    public static String of(long accountId, String direction, long amountPaise, Long balanceAfterPaise, String bankRef, String txnDate,
                            String narration) {
        String ref = normalizeRef(bankRef);
        String base = accountId + "|" + direction + "|" + amountPaise + "|" + (balanceAfterPaise == null ? "" : balanceAfterPaise.toString()) + "|" + ref;
        if (ref.isEmpty()) base += "|" + txnDate;
        if (narration != null) base += "|n:" + narrationFingerprint(narration);
        return sha256(base);
    }

    /**
     * The narration to put in a bank's keys, or null when it stays out. HDFC is exported as both PDF and Excel and the two
     * word the same transaction differently, so its keys ignore narration; the other banks come from one format only.
     */
    public static String narrationFor(String bank, String rawDescription) {
        return "HDFC".equalsIgnoreCase(bank) ? null : (rawDescription == null ? "" : rawDescription);
    }

    /**
     * Trimmed ref; all-digit refs lose their leading zeros ("0000670227147014" -> "670227147014"), so an
     * all-zero ref counts as no ref: the Excel export prints "000000000000000" where the PDF leaves the cell blank.
     */
    public static String normalizeRef(String bankRef) {
        String ref = bankRef == null ? "" : bankRef.trim();
        if (ref.matches("\\d+")) ref = ref.replaceFirst("^0+", "");
        return ref;
    }

    /** Narration reduced to lowercase letters and digits, so line wrapping and spacing differences between exports don't count. */
    public static String narrationFingerprint(String narration) {
        return narration == null ? "" : narration.toLowerCase().replaceAll("[^\\p{L}\\p{N}]", "");
    }

    public static String sha256(String s) { return sha256(s.getBytes(StandardCharsets.UTF_8)); }

    public static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
