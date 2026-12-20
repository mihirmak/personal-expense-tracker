package com.mihir.expenses.classify;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;

/**
 * "The user set this field by hand, so automatic rules must leave it alone."
 * Stored per transaction as a JSON array of field names in {@code transactions.user_overridden_fields}, e.g. {@code ["txnType","categoryId"]}.
 * Everything that reads or tests that column goes through here, so the storage format is defined in exactly one place
 * (and can move to a table later without hunting for {@code instr(...)} literals).
 */
public final class Overrides {
    private static final ObjectMapper JSON = new ObjectMapper();
    private Overrides() {}

    /** SQL: the column of {@code alias} (or the unqualified column when alias is empty) lists this field. */
    public static String has(String alias, String field) { return "instr(" + column(alias) + ", '\"" + checked(field) + "\"') > 0"; }

    /** SQL: the field has NOT been set by hand: automatic rules may change it. */
    public static String hasNot(String alias, String field) { return "instr(" + column(alias) + ", '\"" + checked(field) + "\"') = 0"; }

    private static String column(String alias) { return alias == null || alias.isEmpty() ? "user_overridden_fields" : alias + ".user_overridden_fields"; }

    /** Field names are code constants; this keeps anything else out of SQL text. */
    private static String checked(String field) {
        if (field == null || !field.matches("[A-Za-z]+")) throw new IllegalArgumentException("bad field name: " + field);
        return field;
    }

    /** The stored list as a modifiable list; null, blank or unreadable JSON is "nothing overridden". */
    public static List<String> parse(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            List<String> out = new ArrayList<>();
            for (var n : JSON.readTree(json)) out.add(n.asText());
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static String toJson(List<String> fields) {
        try { return JSON.writeValueAsString(fields); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** Adds a field once; returns the same list for chaining. */
    public static List<String> add(List<String> fields, String field) {
        if (!fields.contains(field)) fields.add(field);
        return fields;
    }
}
