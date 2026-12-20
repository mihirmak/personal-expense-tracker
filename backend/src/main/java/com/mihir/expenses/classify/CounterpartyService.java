package com.mihir.expenses.classify;

import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Resolves truncated bank names (+ VPA fragment + bank) to one counterparty; aliases can be merged by the user. */
@Component
public class CounterpartyService {
    private final JdbcClient jdbc;
    public CounterpartyService(JdbcClient jdbc) { this.jdbc = jdbc; }

    private static final Pattern MERCHANT = Pattern.compile("@okbizaxis|\\.rzp@|billdesk|@pt[a-z]*$|paytmqr", Pattern.CASE_INSENSITIVE);
    private static final Pattern PERSON = Pattern.compile("@(oksbi|okicici|okhdfcbank|okaxis|ybl|ibl|axl)$", Pattern.CASE_INSENSITIVE);

    public record Resolved(Long id, String kind) {}

    public static String guessKind(String vpa, String ifsc) {
        if (ifsc != null && ifsc.equals("YESB0PTMUPI")) return "merchant";
        if (vpa == null) return null;
        if (MERCHANT.matcher(vpa).find()) return "merchant";
        if (PERSON.matcher(vpa).find()) return "person";
        return null;
    }

    /** The counterparty a name already resolves to, or null. Unlike {@link #resolve} it never creates one (safe for previews). */
    public Long find(String bank, String name, String vpa) {
        if (name == null || name.isBlank()) return null;
        return jdbc.sql(
                "SELECT counterparty_id FROM counterparty_aliases WHERE bank = ? AND upper(?) LIKE upper(name_prefix) || '%' " +
                "AND (vpa_fragment IS NULL OR instr(upper(?), upper(vpa_fragment)) > 0) " +
                "ORDER BY length(name_prefix) DESC LIMIT 1").params(bank, name, vpa == null ? "" : vpa)
                .query(Long.class).optional().orElse(null);
    }

    public Resolved resolve(String bank, String name, String vpa, String ifsc) {
        String kind = guessKind(vpa, ifsc);
        if (name == null || name.isBlank()) return new Resolved(null, kind);
        String frag = vpaFragment(vpa);
        Optional<Long> hit = jdbc.sql(
                "SELECT counterparty_id FROM counterparty_aliases WHERE bank = ? AND upper(?) LIKE upper(name_prefix) || '%' " +
                "AND (vpa_fragment IS NULL OR instr(upper(?), upper(vpa_fragment)) > 0) " +
                "ORDER BY length(name_prefix) DESC LIMIT 1").params(bank, name, vpa == null ? "" : vpa)
                .query(Long.class).optional();
        if (hit.isPresent()) return new Resolved(hit.get(), kind);
        jdbc.sql("INSERT INTO counterparties (display_name, kind) VALUES (?, ?)").params(name, kind).update();
        long id = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        jdbc.sql("INSERT INTO counterparty_aliases (counterparty_id, bank, name_prefix, vpa_fragment) VALUES (?, ?, ?, ?)")
                .params(id, bank, name, frag).update();
        return new Resolved(id, kind);
    }

    /** The visible, unmasked part of a VPA, e.g. "ashakumari" from "ashakumari@okhdfcbank"; null when masked/empty. */
    static String vpaFragment(String vpa) {
        if (vpa == null) return null;
        String local = vpa.contains("@") ? vpa.substring(0, vpa.indexOf('@')) : vpa;
        return local.contains("*") || local.length() < 4 ? null : local;
    }

    /** Merge duplicates spelled differently by HDFC and SBI into one counterparty. */
    public void merge(long fromId, long toId) {
        if (fromId == toId) return;
        jdbc.sql("UPDATE counterparty_aliases SET counterparty_id = ? WHERE counterparty_id = ?").params(toId, fromId).update();
        jdbc.sql("UPDATE transactions SET counterparty_id = ? WHERE counterparty_id = ?").params(toId, fromId).update();
        jdbc.sql("DELETE FROM counterparties WHERE id = ?").param(fromId).update();
    }
}
