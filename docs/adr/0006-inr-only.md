# ADR 6: Everything is in Indian rupees

**Status:** accepted

**Context.** `accounts.currency` exists in the schema but no code reads it. Every sum, report and validator assumes one currency, so a foreign-currency account would be silently added to rupee totals.

**Decision.** The product is INR-only. Amounts are integer paise (ADR 1) and carry no currency. Importers must refuse a statement whose currency is not INR rather than guess.

**Consequences.** No exchange-rate handling anywhere. If a foreign account is ever needed, the money type must carry a currency first and the effect view (ADR 3) must convert or exclude it explicitly; adding a second currency without that change would corrupt every total.
