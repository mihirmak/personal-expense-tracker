package com.mihir.expenses.classify;

import com.mihir.expenses.importers.DedupeKeys;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Links bank rows to holdings, creating FD / Zerodha / Shares holdings as needed. Idempotent. */
@Component
public class InvestmentLinker {
    private final JdbcClient jdbc;
    private final InstitutionPack pack;
    public InvestmentLinker(JdbcClient jdbc, InstitutionPack pack) { this.jdbc = jdbc; this.pack = pack; }

    /**
     * The FD that a credit repays: the narration carries its number (holdings named "HDFC FD &lt;number&gt;") and the amount
     * covers the principal still invested. A smaller credit may be an interest payout, so it is left to the rules.
     */
    public Long maturedFd(long userId, String narration, long amountPaise) {
        if (narration == null) return null;
        for (InstitutionPack.FdBank bank : pack.fds()) {
            Long id = maturedFd(bank, userId, narration, amountPaise);
            if (id != null) return id;
        }
        return null;
    }

    private Long maturedFd(InstitutionPack.FdBank bank, long userId, String narration, long amountPaise) {
        for (Map<String, Object> h : jdbc.sql(
                "SELECT i.id, i.name, i.opening_invested_paise + COALESCE((SELECT SUM(t.amount_paise) FROM transactions t " +
                "WHERE t.investment_id = i.id AND t.deleted_at IS NULL AND t.txn_type = 'investment' AND t.direction = 'debit'), 0) AS principal " +
                "FROM investments i WHERE i.user_id = ? AND i.kind = 'fd' AND i.name LIKE ? || '%'").params(userId, bank.namePrefix()).query().listOfRows()) {
            String no = ((String) h.get("name")).substring(bank.namePrefix().length()).trim();
            long principal = ((Number) h.get("principal")).longValue();
            if (no.matches("\\d{10,}") && principal > 0 && amountPaise >= principal
                    && Pattern.compile("(?<!\\d)" + no + "(?!\\d)").matcher(narration).find())
                return ((Number) h.get("id")).longValue();
        }
        return null;
    }

    public void run(long userId) {
        String mine = " AND account_id IN (SELECT id FROM accounts WHERE user_id = " + userId + ")";   // userId is a long, not user input
        // FD opened from mobile banking: one holding per FD number
        for (InstitutionPack.FdBank bank : pack.fds()) for (Map<String, Object> r : jdbc.sql(
                "SELECT id, raw_description, account_id, txn_date FROM transactions " +
                "WHERE channel = 'FD' AND investment_id IS NULL AND deleted_at IS NULL" + mine).query().listOfRows()) {
            Matcher m = bank.pattern().matcher(String.valueOf(r.get("raw_description")));
            if (!m.find()) continue;
            String no = m.group(1);
            long inv = holding(userId, "fd", bank.institution(), bank.namePrefix() + no, DedupeKeys.sha256(no),
                    no.substring(Math.max(0, no.length() - 4)), ((Number) r.get("account_id")).longValue(), (String) r.get("txn_date"));
            link(((Number) r.get("id")).longValue(), inv);
        }
        // Broker: money added (investment) and withdrawn (redemption) both link to the Zerodha holding
        for (InstitutionPack.Broker broker : pack.brokers()) for (Map<String, Object> r : jdbc.sql(
                "SELECT id, account_id, txn_date FROM transactions WHERE investment_id IS NULL AND deleted_at IS NULL " +
                "AND txn_type IN ('investment','investment_redemption') AND upper(raw_description) LIKE '%' || upper(?) || '%'" + mine)
                .param(broker.keyword()).query().listOfRows()) {
            long inv = holding(userId, "broker_cash", broker.institution(), broker.name(), "", null, ((Number) r.get("account_id")).longValue(), (String) r.get("txn_date"));
            link(((Number) r.get("id")).longValue(), inv);
        }
        // Dividends (ACH, or rows a rule marked Dividend): one "Shares" holding, company recorded in the detail table
        for (Map<String, Object> r : jdbc.sql(
                "SELECT id, account_id, txn_date, counterparty_name FROM transactions " +
                "WHERE direction = 'credit' AND investment_id IS NULL AND deleted_at IS NULL AND (channel = 'ACH' OR " +
                "(txn_type = 'income' AND category_id = (SELECT id FROM categories WHERE name = 'Dividend' AND user_id IS NULL) " +
                "AND " + Overrides.hasNot("", "investmentId") + "))" + mine).query().listOfRows()) {
            long inv = holding(userId, "stocks", "Shares", "Shares", "", null, null, (String) r.get("txn_date"));
            link(((Number) r.get("id")).longValue(), inv);
            if (r.get("counterparty_name") != null)
                jdbc.sql("INSERT OR IGNORE INTO investment_holdings_detail (investment_id, symbol_or_company) VALUES (?, ?)")
                        .params(inv, r.get("counterparty_name")).update();
        }
        RedemptionPairing.autoPair(jdbc, userId);
    }

    private long holding(long userId, String kind, String institution, String name, String refHash, String last4, Long fundingAccount, String openedOn) {
        jdbc.sql("INSERT OR IGNORE INTO investments (user_id, kind, institution, name, external_ref_hash, external_ref_last4, funding_account_id, opened_on, source) " +
                 "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'auto_bank')").params(userId, kind, institution, name, refHash, last4, fundingAccount, openedOn).update();
        return jdbc.sql("SELECT id FROM investments WHERE user_id = ? AND kind = ? AND institution = ? AND external_ref_hash = ?")
                .params(userId, kind, institution, refHash).query(Long.class).single();
    }

    private void link(long txnId, long invId) {
        jdbc.sql("UPDATE transactions SET investment_id = ?, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?")
                .params(invId, txnId).update();
    }
}
