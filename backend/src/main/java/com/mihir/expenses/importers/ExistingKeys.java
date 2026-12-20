package com.mihir.expenses.importers;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which of a file's dedupe keys already exist on an account, looked up in a few IN (...) queries instead of one query per row.
 * A 5,000-row statement used to cost 5,000 round trips before the preview could be shown.
 */
public final class ExistingKeys {
    /** Well under SQLite's bound-parameter limit (999 on old builds), even with the account id. */
    static final int CHUNK = 500;

    private ExistingKeys() {}

    /** dedupe_key -> stored raw_description (null when the stored row has none), for the keys that already exist on the account. */
    public static Map<String, String> narrations(JdbcClient jdbc, long accountId, Collection<String> keys) {
        Map<String, String> found = new HashMap<>();
        List<String> distinct = new ArrayList<>(new java.util.LinkedHashSet<>(keys));
        for (int from = 0; from < distinct.size(); from += CHUNK) {
            List<String> chunk = distinct.subList(from, Math.min(distinct.size(), from + CHUNK));
            List<Object> params = new ArrayList<>(chunk.size() + 1);
            params.add(accountId);
            params.addAll(chunk);
            jdbc.sql("SELECT dedupe_key, raw_description FROM transactions WHERE account_id = ? AND dedupe_key IN (" + placeholders(chunk.size()) + ")")
                    .params(params).query().listOfRows()
                    .forEach(r -> found.put((String) r.get("dedupe_key"), (String) r.get("raw_description")));
        }
        return found;
    }

    static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }
}
