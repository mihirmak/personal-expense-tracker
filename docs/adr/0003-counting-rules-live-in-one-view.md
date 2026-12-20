# ADR 3: "How a transaction counts" is defined once, in a database view

**Status:** accepted

**Context.** The same question ("does this row count as spend, income, invested, redeemed, a return, family money, a card bill?") used to be answered by SQL copied into five places with "keep in sync" comments. The answers drifted, and Reports disagreed with Money flow.

**Decision.** Migration V23 defines `v_txn_base` and `v_txn_effect`: one row per transaction, one column per bucket. V24 adds `v_holding_txn` for per-holding figures. Money flow, Reports and every drill-down are `SUM ... GROUP BY` over these views. A rule is changed in the view and nowhere else.

**Consequences.** Totals cannot disagree by construction. Changing a rule means writing a new migration that replaces the view, and the invariants test (`MoneyRulesInvariantTest`) states the rules in assertions (nothing counted twice, family money is never income, ...). The SQL is harder to read than a Java `if`, which is why the rules are also written in words at the top of V23.
