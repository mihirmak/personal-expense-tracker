package com.mihir.expenses.cards;

import com.mihir.expenses.classify.Overrides;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mihir.expenses.classify.RuleEngine;
import com.mihir.expenses.importers.ImportException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/**
 * Links savings-account card-bill payments to the card statements they settle, so the itemised card rows replace the
 * payment as the record of spend instead of being counted next to it.
 *
 * Per card, a payment is filed under the statement carrying its CREDIT CARD PAYMENT row when known. A payment equal to a statement's total due (+-SLACK) is linked to that statement; the rest are laid out in order and applied oldest charge first:
 *   - a "legacy" bucket first: what was already owed when the first imported statement was issued (an older statement
 *     that is not imported; paying it covers nothing we itemise, so such a payment stays a stand-in for spend);
 *   - then one bucket per imported statement: its purchases + finance charges - refunds / cashbacks.
 * A payment can only fill a bucket whose statement is at most MAX_GAP_DAYS older than the payment.
 * A payment's link to a statement carries the part of the payment that landed in that statement's bucket. What is left
 * over (an overpayment) waits for the next statement and is linked when that statement is imported.
 * Only payments whose narration identifies the card are linked automatically: HDFC prints the card's masked number, a
 * Scapia payment names Scapia (or Federal Bank) as the payee. Anything else (a UPI payment to another issuer, CRED, or a payment you had typed as something else) is offered as a suggestion and linked on confirmation.
 * Rebuilt from scratch on every run, except links made by hand (match_locked) and payments unlinked by hand (card_payment_ignored).
 */
@Component
public class CardPaymentMatcher {
    /** HDFC rounds the total due to whole rupees; amounts within this many paise are treated as equal. */
    static final long SLACK = 100;
    /** More than this between two statements of one card means a month is missing: the chain restarts there. */
    static final long MAX_GAP_DAYS = 45;
    private static final Pattern MASKED_CARD = Pattern.compile("[Xx*]{4,}(\\d{4})");
    /** Scapia bills carry no card number: UPI to Scapia (HDFC / SBI narration), or to Federal Bank's card collection id. */
    private static final Pattern SCAPIA_PAYEE = Pattern.compile("(?i)(^UPI-SCAPIA\\b|/SCAPIA\\b|FEDERALBANKL)");

    /** ICICI bill payments from the savings account read "ICICI BANK CREDIT CA..." with no card number. */
    private static final Pattern ICICI_PAYEE = Pattern.compile("(?i)ICICI\\s*BANK\\s*CREDIT\\s*CA");

    private final JdbcClient jdbc;
    private final ObjectMapper om;
    private final RuleEngine rules;

    public CardPaymentMatcher(JdbcClient jdbc, ObjectMapper om, RuleEngine rules) {
        this.jdbc = jdbc; this.om = om; this.rules = rules;
    }

    // ---------------------------------------------------------------- response shapes (field names are the JSON names)

    /** One card with its statements, newest first. */
    public record CardView(long id, @Nullable String last4, String name, String institution, List<CardStatementView> statements) {}

    /** One imported statement: totals, how many rows are itemised, what is still unpaid ("paid", "partly paid" or "unpaid") and the payments filed against it. */
    public record CardStatementView(long statementId, String statementDate, @Nullable String dueDate, long totalDuePaise, long netChargesPaise, long itemisedCount,
                                    long unpaidPaise, String status, List<CardStatementPayment> payments) {}

    /** A savings payment linked to a statement: amountPaise is the part that landed here, paymentPaise the whole payment. */
    public record CardStatementPayment(long txnId, long amountPaise, String method, String txnDate, String account, long paymentPaise,
                                       String creditedOn, String settlesDate) {}

    /** A row itemised on a card statement. */
    public record CardTxnView(long id, String txnDate, String direction, long amountPaise, String txnType, @Nullable String description,
                              @Nullable String rawDescription, @Nullable String category) {}

    /** The statement a card row belongs to (role "card"). */
    public record CardLinkStatement(long id, String statementDate, @Nullable String dueDate, long totalDuePaise) {}

    /** A payment filed under a card statement, seen from a card row (role "card"). */
    public record CardLinkPayment(long txnId, long amountPaise, String txnDate, String account) {}

    /** One statement a savings payment is linked to (role "payment"). locked is 0/1: 1 when the link was made by hand. */
    public record CardPaymentLink(long statementId, long amountPaise, String method, int locked, String statementDate, @Nullable String dueDate, String card,
                                  @Nullable String last4, long itemisedCount, long totalDuePaise) {}

    /** A statement a payment could be settling, or one that still waits for a payment. */
    public record CardLinkCandidate(long statementId, String card, @Nullable String last4, String statementDate, @Nullable String dueDate, long unpaidPaise) {}

    /**
     * What the transaction panel needs about card links. role is "card" (a row on a card statement), "payment" (a savings debit) or "none".
     * Fields that do not apply to the role are null (isCardBill, txnType, coveredPaise, uncoveredPaise, ignored, pairedCardRowId, statement, payments,
     * pairedPaymentId) or empty (links, candidates).
     */
    public record CardLinkView(String role, @Nullable CardLinkStatement statement, @Nullable List<CardLinkPayment> payments, @Nullable Long pairedPaymentId,
                               @Nullable Boolean isCardBill, @Nullable String txnType, List<CardPaymentLink> links, @Nullable Long coveredPaise,
                               @Nullable Long uncoveredPaise, @Nullable Boolean ignored, @Nullable Long pairedCardRowId, List<CardLinkCandidate> candidates) {}

    /** A debit that looks like the payment of a statement. */
    public record CardReviewCandidate(long txnId, String txnDate, long amountPaise, @Nullable String description) {}

    /** A statement still waiting for a payment, with the debits that look like it. */
    public record CardReviewView(long statementId, String card, @Nullable String last4, String statementDate, @Nullable String dueDate, long unpaidPaise,
                                 List<CardReviewCandidate> candidates) {}

    /** A savings debit that can be linked to a statement by hand. */
    public record CardPaymentOption(long txnId, String txnDate, long amountPaise, long remainingPaise, String txnType, String account, @Nullable String description) {}

    // ---------------------------------------------------------------- model

    static class Stmt {
        long id, accountId, opening, credits, purchases, finance, totalDue, calcDue, paymentCredits;
        String date, due;
        long net() { return Math.max(0, purchases + finance - (credits - paymentCredits)); }
    }

    static class Bucket {
        Stmt stmt;      // null for the legacy bucket
        long rem;
    }

    static class Pay {
        long id;
        String date;
        long amount, rem;
        String raw;
    }

    private static String day(Object d) { return d == null ? null : String.valueOf(d).substring(0, 10); }
    private static long num(Object o) { return o == null ? 0 : ((Number) o).longValue(); }

    private List<Stmt> statements(long userId, long cardId) {
        List<Stmt> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.sql("""
                SELECT cs.id, cs.account_id, cs.statement_date, cs.due_date, cs.opening_paise, cs.credits_paise, cs.purchases_paise,
                       cs.finance_paise, cs.total_due_paise, cs.calc_due_paise,
                       COALESCE((SELECT SUM(t.amount_paise) FROM transactions t WHERE t.card_statement_id = cs.id
                                 AND t.direction = 'credit' AND t.txn_type = 'cc_payment' AND t.deleted_at IS NULL), 0) AS pay_credits
                FROM card_statements cs JOIN accounts a ON a.id = cs.account_id
                WHERE a.user_id = ? AND cs.account_id = ? ORDER BY cs.statement_date, cs.id""").params(userId, cardId).query().listOfRows()) {
            Stmt s = new Stmt();
            s.id = num(r.get("id")); s.accountId = num(r.get("account_id"));
            s.date = day(r.get("statement_date")); s.due = day(r.get("due_date"));
            s.opening = num(r.get("opening_paise")); s.credits = num(r.get("credits_paise")); s.purchases = num(r.get("purchases_paise"));
            s.finance = num(r.get("finance_paise")); s.totalDue = num(r.get("total_due_paise")); s.calcDue = num(r.get("calc_due_paise"));
            s.paymentCredits = num(r.get("pay_credits"));
            out.add(s);
        }
        return out;
    }

    private List<Map<String, Object>> cardAccounts(long userId) {
        return jdbc.sql("SELECT id, account_number_last4 AS last4, display_name AS name, institution FROM accounts WHERE user_id = ? AND kind = 'credit_card' ORDER BY id")
                .param(userId).query().listOfRows();
    }

    /** Debits from the user's savings accounts, with how much of each is already linked. */
    private List<Pay> savingsDebits(long userId, String typeFilter) {
        List<Pay> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.sql("""
                SELECT t.id, t.txn_date, t.amount_paise, t.raw_description,
                       t.amount_paise - COALESCE((SELECT SUM(b.amount_paise) FROM card_bill_payments b WHERE b.payment_txn_id = t.id), 0) AS rem
                FROM transactions t JOIN accounts a ON a.id = t.account_id
                WHERE a.user_id = ? AND a.kind = 'savings' AND t.deleted_at IS NULL AND t.direction = 'debit' """ + typeFilter + """
                ORDER BY t.txn_date, t.id""").param(userId).query().listOfRows()) {
            Pay p = new Pay();
            p.id = num(r.get("id")); p.date = day(r.get("txn_date")); p.amount = num(r.get("amount_paise")); p.rem = num(r.get("rem"));
            p.raw = (String) r.get("raw_description");
            out.add(p);
        }
        return out;
    }

    private static String last4Of(String narration) {
        if (narration == null) return null;
        Matcher m = MASKED_CARD.matcher(narration);
        return m.find() ? m.group(1) : null;
    }

    // ---------------------------------------------------------------- automatic linking

    /** Idempotent. Runs after every import and from the "Match card payments" button. */
    public void run(long userId) {
        List<Map<String, Object>> cards = cardAccounts(userId);
        if (cards.isEmpty()) return;
        jdbc.sql("DELETE FROM card_bill_payments WHERE match_locked = 0 AND statement_id IN " +
                 "(SELECT cs.id FROM card_statements cs JOIN accounts a ON a.id = cs.account_id WHERE a.user_id = ?)").param(userId).update();
        jdbc.sql("DELETE FROM card_payment_pairs WHERE card_credit_txn_id IN " +
                 "(SELECT t.id FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.user_id = ? AND a.kind = 'credit_card')").param(userId).update();
        for (Map<String, Object> c : cards) allocate(userId, num(c.get("id")), (String) c.get("last4"), (String) c.get("institution"));
    }

    /**
     * Record that a payment settles the bill of statement {@code settles}. The link is filed under the statement that carries the card's own
     * "CREDIT CARD PAYMENT" row for this payment, when there is one (that is where the credit actually happened); otherwise under {@code settles}.
     * {@code settles_statement_id} remembers which bill it pays, so that bill's unpaid amount and status stay right.
     */
    private void addLink(long settles, Long creditStatement, long paymentId, long amount, String method) {
        long shown = creditStatement != null && creditStatement > 0 ? creditStatement : settles;
        // A statement holds one row per payment. If this payment already has a row there for another bill (it was split across two),
        // keep them apart, or the second amount would be added to the first and its bill would stay "unpaid".
        Long other = jdbc.sql("SELECT COALESCE(settles_statement_id, statement_id) FROM card_bill_payments WHERE statement_id = ? AND payment_txn_id = ?")
                .params(shown, paymentId).query(Long.class).optional().orElse(null);
        if (other != null && other != settles) {
            if (other == shown) shown = settles;
            else jdbc.sql("UPDATE card_bill_payments SET statement_id = settles_statement_id WHERE statement_id = ? AND payment_txn_id = ?")
                    .params(shown, paymentId).update();
        }
        jdbc.sql("INSERT INTO card_bill_payments (statement_id, payment_txn_id, amount_paise, method, match_locked, settles_statement_id) VALUES (?, ?, ?, ?, 0, ?) " +
                 "ON CONFLICT (statement_id, payment_txn_id) DO UPDATE SET amount_paise = card_bill_payments.amount_paise + excluded.amount_paise")
                .params(shown, paymentId, amount, method, settles).update();
    }

    /** Whether a savings-debit narration says it paid this card. */
    static boolean paysCard(String narration, String institution, String last4) {
        if ("SCAPIA".equalsIgnoreCase(institution)) return narration != null && SCAPIA_PAYEE.matcher(narration).find();
        if ("ICICI".equalsIgnoreCase(institution)) return narration != null && ICICI_PAYEE.matcher(narration).find();
        return last4.equals(last4Of(narration));
    }

    private void allocate(long userId, long cardId, String last4, String institution) {
        List<Stmt> stmts = statements(userId, cardId);
        if (stmts.isEmpty() || last4 == null) return;

        // payments of this card: typed card bill and identifying the card in the narration, not unlinked by hand
        List<Pay> pool = new ArrayList<>();
        for (Pay p : savingsDebits(userId, " AND t.txn_type = 'cc_payment' AND t.id NOT IN (SELECT txn_id FROM card_payment_ignored)"))
            if (paysCard(p.raw, institution, last4)) pool.add(p);

        // pair the card's own "CREDIT CARD PAYMENT" rows with the savings debit they came from (same amount, 1 day before to 3 days after)
        Map<Long, Long> pairedCreditStatement = new HashMap<>();   // payment id -> statement carrying its credit row
        Set<Long> taken = new HashSet<>();
        for (Map<String, Object> cr : jdbc.sql("""
                SELECT t.id, t.txn_date, t.amount_paise, t.card_statement_id FROM transactions t
                WHERE t.account_id = ? AND t.direction = 'credit' AND t.txn_type = 'cc_payment' AND t.deleted_at IS NULL
                ORDER BY t.txn_date, t.id""").param(cardId).query().listOfRows()) {
            LocalDate cd = LocalDate.parse(day(cr.get("txn_date")));
            Pay best = null; long bestGap = Long.MAX_VALUE;
            for (Pay p : pool) {
                if (taken.contains(p.id) || p.amount != num(cr.get("amount_paise"))) continue;
                long gap = ChronoUnit.DAYS.between(LocalDate.parse(p.date), cd);
                if (gap < -1 || gap > 3) continue;
                if (Math.abs(gap) < bestGap) { best = p; bestGap = Math.abs(gap); }
            }
            if (best != null) {
                taken.add(best.id);
                pairedCreditStatement.put(best.id, num(cr.get("card_statement_id")));
                jdbc.sql("INSERT OR IGNORE INTO card_payment_pairs (card_credit_txn_id, payment_txn_id) VALUES (?, ?)")
                        .params(cr.get("id"), best.id).update();
            }
        }

        // links made by hand are fixed: they use up part of a payment and part of a statement
        Map<Long, Long> lockedByStatement = new HashMap<>(), lockedByPayment = new HashMap<>();
        for (Map<String, Object> l : jdbc.sql("SELECT statement_id, payment_txn_id, amount_paise FROM card_bill_payments WHERE match_locked = 1 AND statement_id IN " +
                "(SELECT id FROM card_statements WHERE account_id = ?)").param(cardId).query().listOfRows()) {
            lockedByStatement.merge(num(l.get("statement_id")), num(l.get("amount_paise")), Long::sum);
            lockedByPayment.merge(num(l.get("payment_txn_id")), num(l.get("amount_paise")), Long::sum);
        }
        for (Pay p : pool) p.rem = p.amount - lockedByPayment.getOrDefault(p.id, 0L);

        // segments of consecutive statements (a missing month restarts the chain)
        int i = 0;
        while (i < stmts.size()) {
            int j = i + 1;
            while (j < stmts.size() && ChronoUnit.DAYS.between(LocalDate.parse(stmts.get(j - 1).date), LocalDate.parse(stmts.get(j).date)) <= MAX_GAP_DAYS) j++;
            Stmt first = stmts.get(i);
            String segStart = first.date, segEnd = j < stmts.size() ? stmts.get(j).date : "9999-12-31";

            List<Bucket> buckets = new ArrayList<>();
            Bucket legacy = new Bucket();
            legacy.rem = Math.max(0, first.opening);
            buckets.add(legacy);
            for (int k = i; k < j; k++) {
                Bucket b = new Bucket();
                b.stmt = stmts.get(k);
                b.rem = b.stmt.net() - lockedByStatement.getOrDefault(b.stmt.id, 0L);
                if (k == i && first.opening < 0) b.rem = Math.max(0, b.rem + first.opening);   // an overpayment carried in already covers part of it
                buckets.add(b);
            }

            for (Pay p : pool) {
                Long inCycle = pairedCreditStatement.get(p.id);
                boolean mine = (p.date.compareTo(segStart) >= 0 && p.date.compareTo(segEnd) < 0) || (inCycle != null && inCycle == first.id);
                if (!mine || p.rem <= SLACK) continue;
                long r = p.rem;

                // 1) a payment that equals a statement's total due (or what is still owed on it), within SLACK, belongs to that statement,
                //    whatever older statements still show as unpaid: the nearest statement issued up to MAX_GAP_DAYS before the payment wins.
                //    A total-due payment also settles whatever that total carried over from before, so older open buckets are closed.
                int hit = -1; long hitGap = Long.MAX_VALUE;
                for (int bi = 1; bi < buckets.size(); bi++) {
                    Bucket b = buckets.get(bi);
                    if (b.rem <= SLACK) continue;
                    boolean sameAsDue = Math.abs(r - b.stmt.totalDue) <= SLACK;
                    if (!sameAsDue && Math.abs(r - b.rem) > SLACK) continue;
                    long gap = ChronoUnit.DAYS.between(LocalDate.parse(b.stmt.date), LocalDate.parse(p.date));
                    if (gap < -1 || gap > MAX_GAP_DAYS) continue;
                    if (Math.abs(gap) < hitGap) { hit = bi; hitGap = Math.abs(gap); }
                }
                if (hit >= 0) {
                    Bucket b = buckets.get(hit);
                    addLink(b.stmt.id, pairedCreditStatement.get(p.id), p.id, r, "amount_date");
                    if (Math.abs(r - b.stmt.totalDue) <= SLACK) for (int bi = 0; bi < hit; bi++) buckets.get(bi).rem = 0;
                    b.rem -= r;
                    continue;
                }

                // 2) otherwise fill the oldest open bucket first
                for (Bucket b : buckets) {
                    if (r <= SLACK) break;
                    if (b.rem <= 0) continue;
                    // a payment made long after a statement was issued is paying a later one (not imported): leave the old one unpaid
                    String latest = LocalDate.parse(b.stmt == null ? first.date : b.stmt.date).plusDays(MAX_GAP_DAYS).toString();
                    if (p.date.compareTo(latest) > 0) continue;
                    long take = Math.abs(r - b.rem) <= SLACK ? r : Math.min(r, b.rem);
                    if (b.stmt != null) addLink(b.stmt.id, pairedCreditStatement.get(p.id), p.id, take, "card_no");
                    b.rem -= take;
                    r -= take;
                }
            }
            i = j;
        }
    }

    // ---------------------------------------------------------------- reading

    /** What each statement still has unpaid (net charges less linked payments), by statement id. */
    private Map<Long, Long> unpaid(long userId) {
        Map<Long, Long> out = new HashMap<>();
        for (Map<String, Object> c : cardAccounts(userId))
            for (Stmt s : statements(userId, num(c.get("id")))) {
                long linked = jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE COALESCE(settles_statement_id, statement_id) = ?").param(s.id).query(Long.class).single();
                out.put(s.id, s.net() - linked);
            }
        return out;
    }

    /** Cards view: every statement with its itemised total, linked payments and what is still unpaid. */
    public List<CardView> cards(long userId) {
        Map<Long, Long> unpaid = unpaid(userId);
        List<CardView> out = new ArrayList<>();
        for (Map<String, Object> c : cardAccounts(userId)) {
            List<CardStatementView> list = new ArrayList<>();
            List<Stmt> stmts = statements(userId, num(c.get("id")));
            Collections.reverse(stmts);
            for (Stmt s : stmts) {
                long itemised = jdbc.sql("SELECT COUNT(*) FROM transactions WHERE card_statement_id = ? AND deleted_at IS NULL").param(s.id).query(Long.class).single();
                long rem = unpaid.getOrDefault(s.id, 0L);
                String status = rem <= SLACK ? "paid" : rem < s.net() - SLACK ? "partly paid" : "unpaid";
                List<CardStatementPayment> payments = jdbc.sql("""
                    SELECT b.payment_txn_id AS txnId, b.amount_paise AS amountPaise, b.method, t.txn_date AS txnDate, a.display_name AS account, t.amount_paise AS paymentPaise,
                           cr.statement_date AS creditedOn, st.statement_date AS settlesDate
                    FROM card_bill_payments b JOIN transactions t ON t.id = b.payment_txn_id JOIN accounts a ON a.id = t.account_id
                    JOIN card_statements cr ON cr.id = b.statement_id JOIN card_statements st ON st.id = COALESCE(b.settles_statement_id, b.statement_id)
                    WHERE b.statement_id = ? OR b.settles_statement_id = ? ORDER BY t.txn_date, t.id""").params(s.id, s.id).query(CardStatementPayment.class).list();
                list.add(new CardStatementView(s.id, s.date, s.due, s.totalDue, s.net(), itemised, Math.max(0, rem), status, payments));
            }
            out.add(new CardView(num(c.get("id")), (String) c.get("last4"), (String) c.get("name"), (String) c.get("institution"), list));
        }
        return out;
    }

    /** The itemised rows of one imported statement, in statement order (oldest first), for the Cards tab. */
    public List<CardTxnView> statementTransactions(long userId, long statementId) {
        return jdbc.sql("""
                SELECT t.id, t.txn_date AS txnDate, t.direction, t.amount_paise AS amountPaise, t.txn_type AS txnType,
                       COALESCE(NULLIF(t.description, ''), t.counterparty_name, t.raw_description) AS description,
                       t.raw_description AS rawDescription, c.name AS category
                FROM transactions t
                JOIN card_statements cs ON cs.id = t.card_statement_id
                JOIN accounts a ON a.id = cs.account_id
                LEFT JOIN categories c ON c.id = t.category_id
                WHERE cs.id = ? AND a.user_id = ? AND t.deleted_at IS NULL
                ORDER BY t.txn_date, t.id""").params(statementId, userId).query(CardTxnView.class).list();
    }

    /** Everything the transaction panel needs about card links for one transaction. */
    public CardLinkView forTransaction(long userId, long txnId) {
        Map<String, Object> t = jdbc.sql("""
                SELECT t.id, t.txn_date, t.direction, t.amount_paise, t.txn_type, t.card_statement_id, t.raw_description, a.kind AS account_kind, a.display_name AS account
                FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND a.user_id = ? AND t.deleted_at IS NULL""")
                .params(txnId, userId).query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
        if ("credit_card".equals(t.get("account_kind"))) {
            CardLinkStatement st = t.get("card_statement_id") == null ? null : jdbc.sql(
                    "SELECT cs.id, cs.statement_date AS statementDate, cs.due_date AS dueDate, cs.total_due_paise AS totalDuePaise FROM card_statements cs WHERE cs.id = ?")
                    .param(t.get("card_statement_id")).query(CardLinkStatement.class).optional().orElse(null);
            List<CardLinkPayment> payments = st == null ? null : jdbc.sql("""
                    SELECT b.payment_txn_id AS txnId, b.amount_paise AS amountPaise, t.txn_date AS txnDate, a.display_name AS account
                    FROM card_bill_payments b JOIN transactions t ON t.id = b.payment_txn_id JOIN accounts a ON a.id = t.account_id
                    WHERE b.statement_id = ? ORDER BY t.txn_date""").param(st.id()).query(CardLinkPayment.class).list();
            Long paired = jdbc.sql("SELECT payment_txn_id FROM card_payment_pairs WHERE card_credit_txn_id = ?").param(txnId).query(Long.class).optional().orElse(null);
            return new CardLinkView("card", st, payments, paired, null, null, List.of(), null, null, null, null, List.of());
        }
        if (!"debit".equals(t.get("direction"))) return new CardLinkView("none", null, null, null, null, null, List.of(), null, null, null, null, List.of());
        long amount = num(t.get("amount_paise"));
        List<CardPaymentLink> links = jdbc.sql("""
                SELECT b.statement_id AS statementId, b.amount_paise AS amountPaise, b.method, b.match_locked AS locked, cs.statement_date AS statementDate,
                       cs.due_date AS dueDate, ca.display_name AS card, ca.account_number_last4 AS last4,
                       (SELECT COUNT(*) FROM transactions x WHERE x.card_statement_id = cs.id AND x.deleted_at IS NULL) AS itemisedCount,
                       cs.total_due_paise AS totalDuePaise
                FROM card_bill_payments b JOIN card_statements cs ON cs.id = b.statement_id JOIN accounts ca ON ca.id = cs.account_id
                WHERE b.payment_txn_id = ? ORDER BY cs.statement_date""").param(txnId).query(CardPaymentLink.class).list();
        long covered = 0;
        for (CardPaymentLink l : links) covered += l.amountPaise();
        boolean ignored = jdbc.sql("SELECT COUNT(*) FROM card_payment_ignored WHERE txn_id = ?").param(txnId).query(Long.class).single() > 0;
        Long pairedCardRow = jdbc.sql("SELECT card_credit_txn_id FROM card_payment_pairs WHERE payment_txn_id = ?").param(txnId).query(Long.class).optional().orElse(null);
        List<CardLinkCandidate> candidates = links.isEmpty() && !ignored ? candidatesFor(userId, day(t.get("txn_date")), amount) : List.of();
        return new CardLinkView("payment", null, null, null, "cc_payment".equals(t.get("txn_type")), (String) t.get("txn_type"), links, covered, amount - covered,
                ignored, pairedCardRow, candidates);
    }

    /** Statements this payment could be settling: still unpaid and the payment's amount fits what is unpaid, shortly after the statement date. */
    private List<CardLinkCandidate> candidatesFor(long userId, String date, long amount) {
        Map<Long, Long> unpaid = unpaid(userId);
        List<CardLinkCandidate> out = new ArrayList<>();
        for (Map<String, Object> c : cardAccounts(userId))
            for (Stmt s : statements(userId, num(c.get("id")))) {
                long rem = unpaid.getOrDefault(s.id, 0L);
                if (rem <= SLACK) continue;
                LocalDate from = LocalDate.parse(s.date), to = (s.due == null ? from.plusDays(25) : LocalDate.parse(s.due)).plusDays(10);
                LocalDate d = LocalDate.parse(date);
                if (d.isBefore(from) || d.isAfter(to)) continue;
                boolean exact = Math.abs(amount - rem) <= SLACK || Math.abs(amount - s.totalDue) <= SLACK;
                if (!exact) continue;
                out.add(new CardLinkCandidate(s.id, (String) c.get("name"), (String) c.get("last4"), s.date, s.due, rem));
            }
        return out;
    }

    /** Statements waiting for a payment, each with the debits that look like it (for the review list). */
    public List<CardReviewView> review(long userId) {
        Map<Long, Long> unpaid = unpaid(userId);
        List<CardReviewView> out = new ArrayList<>();
        List<Pay> debits = savingsDebits(userId, " AND t.id NOT IN (SELECT txn_id FROM card_payment_ignored)");
        for (Map<String, Object> c : cardAccounts(userId))
            for (Stmt s : statements(userId, num(c.get("id")))) {
                long rem = unpaid.getOrDefault(s.id, 0L);
                if (rem <= SLACK) continue;
                LocalDate from = LocalDate.parse(s.date), to = (s.due == null ? from.plusDays(25) : LocalDate.parse(s.due)).plusDays(10);
                List<CardReviewCandidate> cands = new ArrayList<>();
                for (Pay p : debits) {
                    LocalDate d = LocalDate.parse(p.date);
                    if (d.isBefore(from) || d.isAfter(to) || p.rem <= SLACK) continue;
                    if (Math.abs(p.amount - rem) > SLACK && Math.abs(p.amount - s.totalDue) > SLACK) continue;
                    cands.add(new CardReviewCandidate(p.id, p.date, p.amount, p.raw));
                }
                out.add(new CardReviewView(s.id, (String) c.get("name"), (String) c.get("last4"), s.date, s.due, rem, cands));
            }
        return out;
    }

    /**
     * Savings debits that could be linked to one statement by hand: anything with part of its amount still unallocated,
     * whatever its type, narration or amount (that is the point: these are the payments automatic matching can't recognise).
     * By default only debits from 15 days before the statement to 75 days after; {@code all} lifts the date window.
     * {@code q} filters on narration text, or on an amount in rupees ("12500", "12,500.50").
     */
    public List<CardPaymentOption> paymentOptions(long userId, long statementId, String q, boolean all) {
        Map<String, Object> st = jdbc.sql("SELECT cs.statement_date AS d FROM card_statements cs JOIN accounts a ON a.id = cs.account_id WHERE cs.id = ? AND a.user_id = ?")
                .params(statementId, userId).query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Statement not found"));
        LocalDate sd = LocalDate.parse(day(st.get("d")));
        String text = q == null ? "" : q.trim().toLowerCase();
        Long amountFilter = null;
        if (!text.isEmpty() && text.matches("[0-9,]+(\\.[0-9]{1,2})?")) {
            try { amountFilter = new java.math.BigDecimal(text.replace(",", "")).movePointRight(2).longValueExact(); } catch (ArithmeticException ignore) { }
        }
        List<CardPaymentOption> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.sql("""
                SELECT t.id, t.txn_date, t.amount_paise, t.txn_type, t.raw_description, a.display_name AS account,
                       t.amount_paise - COALESCE((SELECT SUM(b.amount_paise) FROM card_bill_payments b WHERE b.payment_txn_id = t.id), 0) AS rem
                FROM transactions t JOIN accounts a ON a.id = t.account_id
                WHERE a.user_id = ? AND a.kind = 'savings' AND t.deleted_at IS NULL AND t.direction = 'debit'
                  AND t.id NOT IN (SELECT payment_txn_id FROM card_bill_payments WHERE statement_id = ?)
                ORDER BY t.txn_date DESC, t.id DESC""").params(userId, statementId).query().listOfRows()) {
            long rem = num(r.get("rem"));
            if (rem <= SLACK) continue;
            LocalDate d = LocalDate.parse(day(r.get("txn_date")));
            if (!all && (d.isBefore(sd.minusDays(15)) || d.isAfter(sd.plusDays(75)))) continue;
            if (!text.isEmpty()) {
                boolean byText = String.valueOf(r.get("raw_description")).toLowerCase().contains(text);
                boolean byAmount = amountFilter != null && (num(r.get("amount_paise")) == amountFilter || rem == amountFilter);
                if (!byText && !byAmount) continue;
            }
            out.add(new CardPaymentOption(num(r.get("id")), day(r.get("txn_date")), num(r.get("amount_paise")), rem, (String) r.get("txn_type"),
                    (String) r.get("account"), (String) r.get("raw_description")));
            if (out.size() >= 100) break;
        }
        return out;
    }

    // ---------------------------------------------------------------- by hand

    /**
     * Link a savings payment to a statement. A payment typed as something else (for example an insurance investment) must be
     * confirmed with {@code retype}: it becomes a card-bill payment and loses its holding, so it is not counted twice.
     */
    public void link(long userId, long paymentId, long statementId, Long amountPaise, boolean retype) {
        Map<String, Object> p = jdbc.sql("""
                SELECT t.id, t.amount_paise, t.direction, t.txn_type, t.investment_id, t.category_id, t.user_overridden_fields, a.kind
                FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND a.user_id = ? AND t.deleted_at IS NULL""")
                .params(paymentId, userId).query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Transaction not found"));
        if (!"debit".equals(p.get("direction")) || !"savings".equals(p.get("kind")))
            throw new ImportException(422, "Only a debit from a savings account can pay a card bill.");
        Map<String, Object> s = jdbc.sql("SELECT cs.id FROM card_statements cs JOIN accounts a ON a.id = cs.account_id WHERE cs.id = ? AND a.user_id = ?")
                .params(statementId, userId).query().listOfRows().stream().findFirst().orElseThrow(() -> new ImportException(404, "Statement not found"));
        boolean typed = "cc_payment".equals(p.get("txn_type"));
        if (!typed && !retype)
            throw new ImportException(409, "CONFIRM_RETYPE: this payment is typed '" + p.get("txn_type") + "'. Linking it makes it a card-bill payment" +
                    (p.get("investment_id") != null ? " and detaches it from its holding" : "") + "; tag the itemised card rows instead.");

        long amount = num(p.get("amount_paise"));
        // what this payment already has with this very statement is being replaced, so it doesn't count as used
        long ownLink = jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE payment_txn_id = ? AND statement_id = ?").params(paymentId, statementId).query(Long.class).single();
        long linkedAlready = jdbc.sql("SELECT COALESCE(SUM(amount_paise), 0) FROM card_bill_payments WHERE payment_txn_id = ?").param(paymentId).query(Long.class).single() - ownLink;
        long payRem = amount - linkedAlready;
        long stmtRem = unpaid(userId).getOrDefault(statementId, 0L) + ownLink;
        long amt;
        if (amountPaise != null) amt = amountPaise;
        // a statement with nothing left to pay (total due 0: its charges were absorbed by an earlier payment) can still be linked by hand: the whole payment
        else if (stmtRem <= SLACK) amt = payRem;
        else amt = Math.abs(payRem - stmtRem) <= SLACK ? payRem : Math.min(payRem, stmtRem);
        if (amt <= 0 || amt > payRem) throw new ImportException(422, "Nothing left to link: the payment has " + payRem + " paise unallocated.");

        if (!typed) retypeAsCardBill(paymentId, p);
        jdbc.sql("DELETE FROM card_payment_ignored WHERE txn_id = ?").param(paymentId).update();
        jdbc.sql("INSERT INTO card_bill_payments (statement_id, payment_txn_id, amount_paise, method, match_locked) VALUES (?, ?, ?, 'manual', 1) " +
                 "ON CONFLICT (statement_id, payment_txn_id) DO UPDATE SET amount_paise = excluded.amount_paise, method = 'manual', match_locked = 1")
                .params(statementId, paymentId, amt).update();
        run(userId);
    }

    /** Remove every link of a payment; automatic matching won't link it again until {@link #automatic}. The type change from a confirmed link stays (see its edit history). */
    public void unlink(long userId, long paymentId) {
        own(userId, paymentId);
        jdbc.sql("DELETE FROM card_bill_payments WHERE payment_txn_id = ?").param(paymentId).update();
        jdbc.sql("INSERT OR IGNORE INTO card_payment_ignored (txn_id) VALUES (?)").param(paymentId).update();
        run(userId);
    }

    public void automatic(long userId, long paymentId) {
        own(userId, paymentId);
        jdbc.sql("DELETE FROM card_payment_ignored WHERE txn_id = ?").param(paymentId).update();
        run(userId);
    }

    private void own(long userId, long txnId) {
        if (jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE t.id = ? AND a.user_id = ?")
                .params(txnId, userId).query(Long.class).single() == 0)
            throw new ImportException(404, "Transaction not found");
    }

    @SuppressWarnings("unchecked")
    private void retypeAsCardBill(long id, Map<String, Object> p) {
        Long cat = rules.categoryId("Card bill");
        List<String> ov = Overrides.parse((String) p.get("user_overridden_fields"));
        edit(id, "txnType", (String) p.get("txn_type"), "cc_payment");
        if (!ov.contains("txnType")) ov.add("txnType");
        if (p.get("investment_id") != null) {
            edit(id, "investmentId", String.valueOf(p.get("investment_id")), null);
            if (!ov.contains("investmentId")) ov.add("investmentId");
        }
        if (cat != null && !Objects.equals(p.get("category_id") == null ? null : num(p.get("category_id")), cat)) {
            edit(id, "categoryId", p.get("category_id") == null ? null : String.valueOf(p.get("category_id")), String.valueOf(cat));
            if (!ov.contains("categoryId")) ov.add("categoryId");
        }
        try {
            jdbc.sql("UPDATE transactions SET txn_type = 'cc_payment', investment_id = NULL, category_id = COALESCE(?, category_id), needs_review = 0, " +
                     "user_overridden_fields = ?, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id = ?")
                    .params(cat, om.writeValueAsString(ov), id).update();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private void edit(long id, String field, String oldValue, String newValue) {
        jdbc.sql("INSERT INTO transaction_edits (transaction_id, field, old_value, new_value) VALUES (?, ?, ?, ?)").params(id, field, oldValue, newValue).update();
    }
}
