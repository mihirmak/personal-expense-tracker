package com.mihir.expenses.classify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Ordered rules: lower priority number first; at equal priority a user's own rule beats a seeded one. First match wins.
 * Rules made with "apply to all from this counterparty" get priority 0, so they always run first.
 *
 * match_json keys (all given keys must match): channel, direction, counterparty (exact name), counterparty_prefix,
 * contains_all[] / contains_any[] (raw narration, case-insensitive), amount_min / amount_max (rupees, inclusive).
 * A rule can also set a holding (set_investment_id) for the transactions it matches.
 */
@Component
public class RuleEngine {
    private static final Logger log = LoggerFactory.getLogger(RuleEngine.class);
    private final JdbcClient jdbc;
    private final ObjectMapper om;
    /** Parsed rule bodies by their JSON text: a rule is parsed once, not once per statement row. Cleared when it grows large. */
    private final Map<String, Optional<JsonNode>> parsed = new ConcurrentHashMap<>();

    public RuleEngine(JdbcClient jdbc, ObjectMapper om) { this.jdbc = jdbc; this.om = om; }

    public record Facts(String channel, String direction, String raw, String counterparty, long amountPaise) {}
    public record Result(String txnType, Long categoryId, boolean needsReview, Long investmentId) {}

    /** A user's rules read once, for classifying many rows (an import) without a query per row. */
    public record RuleSet(List<Map<String, Object>> own, List<Map<String, Object>> all) {}

    public RuleSet load(long userId) {
        return new RuleSet(
            jdbc.sql("SELECT match_json, set_txn_type, set_category_id, set_investment_id FROM categorization_rules " +
                     "WHERE user_id = ? AND weak = 0 ORDER BY priority ASC, id ASC").param(userId).query().listOfRows(),
            jdbc.sql("SELECT match_json, set_txn_type, set_category_id, set_investment_id, weak FROM categorization_rules WHERE user_id IS NULL OR user_id = ? " +
                     "ORDER BY priority ASC, is_seed ASC, id ASC").param(userId).query().listOfRows());
    }

    /** The first of the user's own (not seeded, not weak) rules that matches: an explicit instruction, so it beats any suggestion. */
    public Optional<Result> ownRule(Facts f, long userId) { return ownRule(f, load(userId)); }

    public Optional<Result> ownRule(Facts f, RuleSet rules) {
        for (Map<String, Object> r : rules.own()) {
            if (matches((String) r.get("match_json"), f)) {
                Object cat = r.get("set_category_id"), inv = r.get("set_investment_id");
                return Optional.of(new Result((String) r.get("set_txn_type"), cat == null ? null : ((Number) cat).longValue(),
                        false, inv == null ? null : ((Number) inv).longValue()));
            }
        }
        return Optional.empty();
    }

    public Result classify(Facts f, long userId) { return classify(f, load(userId)); }

    public Result classify(Facts f, RuleSet rules) {
        for (Map<String, Object> r : rules.all()) {
            if (matches((String) r.get("match_json"), f)) {
                Object cat = r.get("set_category_id"), inv = r.get("set_investment_id");
                return new Result((String) r.get("set_txn_type"), cat == null ? null : ((Number) cat).longValue(),
                        ((Number) r.get("weak")).intValue() == 1, inv == null ? null : ((Number) inv).longValue());
            }
        }
        if (f.direction().equals("credit"))
            return new Result("income", categoryId("Income Other"), true, null);   // unknown inflow: needs review
        return new Result("expense", null, f.channel().equals("OTHER"), null);
    }

    /** The parsed rule, or null (logged once) when its JSON is unreadable: such a rule matches nothing instead of failing the import. */
    private JsonNode parse(String json) {
        if (parsed.size() > 5000) parsed.clear();
        return parsed.computeIfAbsent(json == null ? "" : json, k -> {
            try {
                JsonNode n = om.readTree(k);
                if (n != null && n.isObject()) return Optional.of(n);
                log.warn("Ignoring categorization rule whose match_json is not an object: {}", k);
            } catch (Exception e) {
                log.warn("Ignoring categorization rule with malformed match_json {}: {}", k, e.getMessage());
            }
            return Optional.empty();
        }).orElse(null);
    }

    boolean matches(String json, Facts f) {
        JsonNode m = parse(json);
        if (m == null) return false;
        try {
            if (m.has("channel") && !m.get("channel").asText().equals(f.channel())) return false;
            if (m.has("direction") && !m.get("direction").asText().equals(f.direction())) return false;
            if (m.has("counterparty") && (f.counterparty() == null
                    || !m.get("counterparty").asText().equalsIgnoreCase(f.counterparty()))) return false;
            if (m.has("counterparty_prefix") && (f.counterparty() == null
                    || !f.counterparty().toUpperCase().startsWith(m.get("counterparty_prefix").asText().toUpperCase()))) return false;
            String raw = f.raw() == null ? "" : f.raw().toUpperCase();
            if (m.has("contains_all"))
                for (JsonNode n : m.get("contains_all")) if (!raw.contains(n.asText().toUpperCase())) return false;
            if (m.has("contains_any")) {
                boolean any = false;
                for (JsonNode n : m.get("contains_any")) if (raw.contains(n.asText().toUpperCase())) { any = true; break; }
                if (!any) return false;
            }
            // amounts are written in rupees in the rule and compared in paise
            if (m.has("amount_min") && f.amountPaise() < Math.round(m.get("amount_min").asDouble() * 100)) return false;
            if (m.has("amount_max") && f.amountPaise() > Math.round(m.get("amount_max").asDouble() * 100)) return false;
            return true;
        } catch (RuntimeException e) {   // e.g. a numeric field holding text
            log.warn("Rule {} could not be evaluated: {}", json, e.getMessage());
            return false;
        }
    }

    public Long categoryId(String name) {
        return jdbc.sql("SELECT id FROM categories WHERE name = ? AND user_id IS NULL").param(name).query(Long.class).optional().orElse(null);
    }

    /** "Apply to all from this counterparty": store a user rule and re-apply it to untouched rows. */
    public long createCounterpartyRule(String counterparty, String txnType, Long categoryId, long userId) {
        if (categoryId != null && jdbc.sql("SELECT COUNT(*) FROM categories WHERE id = ? AND (user_id IS NULL OR user_id = ?)").params(categoryId, userId).query(Long.class).single() == 0)
            throw new com.mihir.expenses.importers.ImportException(422, "Category not found");
        String json;
        try { json = om.writeValueAsString(Map.of("counterparty", counterparty)); }
        catch (Exception e) { throw new IllegalStateException(e); }
        jdbc.sql("INSERT INTO categorization_rules (priority, match_json, set_txn_type, set_category_id, weak, is_seed, user_id) VALUES (0, ?, ?, ?, 0, 0, ?)")
                .params(json, txnType, categoryId, userId).update();
        long id = jdbc.sql("SELECT last_insert_rowid()").query(Long.class).single();
        // skip fields the user already set by hand (user_overridden_fields)
        jdbc.sql("UPDATE transactions SET " +
                 "txn_type = CASE WHEN ? IS NOT NULL AND " + Overrides.hasNot("", "txnType") + " THEN ? ELSE txn_type END, " +
                 "category_id = CASE WHEN ? IS NOT NULL AND " + Overrides.hasNot("", "categoryId") + " THEN ? ELSE category_id END, " +
                 "needs_review = 0, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') " +
                 "WHERE upper(counterparty_name) = upper(?) AND deleted_at IS NULL " +
                 "AND account_id IN (SELECT id FROM accounts WHERE user_id = ?)")
                .params(txnType, txnType, categoryId, categoryId, counterparty, userId).update();
        return id;
    }
}
