# ADR 1: Money is stored and computed as integer paise

**Status:** accepted

**Context.** The ledger adds up thousands of amounts and checks them against bank totals to the paisa. Binary floating point cannot represent most decimal amounts exactly, and rounding drift would make the "does this statement reconcile?" checks flaky.

**Decision.** Every amount is a whole number of paise (`long` in Java, `INTEGER` in SQLite, `number` in the UI). Text is converted once, at the edge, by `Money.parse` / `Money.fromDouble`: it rounds half-up to the paisa there, and refuses anything that is not a number or is absurdly large. Display formatting (`inr()`) is the only place that divides by 100.

**Consequences.** Sums and comparisons are exact; the statement validators can demand equality, not "close enough". Any percentage is computed in integer arithmetic with the rounding rule written down at the call site (e.g. bill tolerance uses `abs(amount - expected) * 100 > expected * tolerance`). The cost is that every API field is named `...Paise` and the UI must never format a raw value.
