# ADR 5: Imports can be undone, and imported rows stay locked otherwise

**Status:** accepted

**Context.** Imported rows are facts from the bank, so database triggers forbid editing their amount, date and text, and forbid deleting them. That protects the ledger, but it meant a wrong parser or rule run could only be repaired by editing the database by hand.

**Decision.** Every imported row carries its `import_id`. `ImportRollbackService` removes an import, its rows and everything attached to them (edit history, bill and card-payment links, redemption pairs, the card statement it created, valuations) in one transaction, writes an audit row to `import_rollbacks`, and unlinks (does not delete) the other side of any transfer pair. The delete trigger stands aside only while a single marker row exists in `rollback_guard`, which only this service inserts, inside that same transaction.

**Consequences.** A bad import is a two-click fix, and re-importing the same file afterwards works normally. Hand edits made to the removed rows are lost; the confirmation dialog says how many. PPF statement imports have their own table and are not covered. The guard table is the one deliberate hole in the immutability triggers, so it is tested (`ImportRollbackServiceTest`).
