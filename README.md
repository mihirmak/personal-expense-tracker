# Personal Expense Tracker

Multi-user (pick the user in the top bar), local-only. Imports HDFC (`.xls` or `.pdf`) and SBI (`.xlsx`) statements, SBI PPF statements (`.xlsx`), plus manual cash entries,
into SQLite — idempotently — and shows them in a React UI. See `plan.md` for the design.

## Run

```
cd backend  && ./gradlew bootRun     # JDK 21 required; http://127.0.0.1:8080
cd frontend && npm ci && npm run dev   # http://localhost:5173 (proxies /api)
```

Checks (also run by CI in `.github/workflows/ci.yml`): `cd backend && ./gradlew test`; `cd frontend && npm run lint && npm run format:check && npm run typecheck && npm test && npm run build`.
Enable the secret scan locally with `pre-commit install` (see `.pre-commit-config.yaml`). Statements, databases, backups and the planning notes
(`plan.md`, `credit-card-import-plan.md`) are git-ignored on purpose; the plan documents are historical design notes and may lag the code.

**Safety**: the API only answers requests addressed to a loopback host (`localhost`, `127.0.0.1`, `[::1]`) and every `/api` call must carry `X-User-Id`.
This is a guard against other websites driving your local server, not authentication.

**Docs**: `docs/user-guide.md` is the monthly routine and what to do when something goes wrong; `docs/adr/` records the main design decisions (money as paise, one SQLite connection, counting rules in one view, local-only API, undoable imports). `scripts/bench_reports.py` times the report queries on a large synthetic ledger.

**Upload limits**: files up to 20 MB, PDFs up to 200 pages, at most 50,000 rows per statement.

**Backups**: a verified copy of the database (`VACUUM INTO` + integrity check) is made automatically once a day and before any pending schema migration,
into `~/.expense-tracker/backups/` (`tracker.backup.*` settings; the newest 14 daily and 10 pre-migration copies are kept, manual ones never pruned).
The Backup button makes a manual copy; `GET /api/backups` lists them. To restore, stop the backend and run `scripts/restore-backup.sh` (it lists the
backups, refuses a corrupt one and keeps the replaced database as `replaced-<time>.db`).

**Status and housekeeping**: a line under the top bar shows the newest transaction, the age of the last backup and how many rows await review
(`GET /api/status` has the detail per account, the schema level and the database size). Previews and failed uploads that were never committed are removed after
`tracker.preview.retention-days` (default 30; 0 turns it off).

**Undo an import**: Import → history → *Undo this import* shows what will be removed (and any transfer links in other imports that will be unlinked),
then deletes the import's rows and its card statements/valuations in one transaction, with an audit row. `GET /api/imports/{id}/rollback-impact`,
`POST /api/imports/{id}/rollback`. Importing the same file again afterwards works normally.

The database is `~/.expense-tracker/expenses.db` (override with `TRACKER_DB_PATH`). Each user has their own accounts, cash, holdings, imports and rules; the
selected user is sent as an `X-User-Id` header (defaults to user 1, the original data). A user's *own names*
(the truncated name prefix their banks print for them, e.g. `ASHA KU`) are used to spot self transfers whose
other leg isn't imported yet; set them when adding the user (`PATCH /api/users/{id}` to change). The Backup button writes a copy
to `~/.expense-tracker/backups/`.

HDFC PDFs (net-banking download, password protected or not) go through the same preview, validation and
commit as Excel. Rows are rebuilt from the table's cell boxes, so wrapped narrations stay with their row and read
exactly like the Excel text. Duplicate detection ignores leading zeros in numeric refs (Excel prints `0000` + RRN,
the PDF the bare RRN; an all-zero ref counts as none), so a PDF and an Excel file covering the same days don't
double-import; migration V8 re-keys rows imported before this change.

**Self transfers**: legs are paired automatically when both banks print the same UPI RRN, or — for NEFT/IMPS or rows you
marked *self_transfer* by hand — when exactly one opposite leg of the same amount sits in another of your accounts within 3 days.
Pairing re-runs after every import and every type change; *⇄ Pair self transfers* runs it now. For anything ambiguous, open the
row and use **Link other side** (suggested matches, or any row by ID); **Unlink** undoes a pair and it won't be re-paired automatically.
`GET /api/transactions/{id}/transfer-candidates`, `POST|DELETE /api/transactions/{id}/transfer-link` `{"peerId": n}`, `POST /api/transactions/match-transfers`.

**Flag for review**: click ⚑ on any transaction row (or use the box in its detail panel, with an optional note) to come
back to it later; the ⚑ Flagged button filters to those rows. Unlike the rules' automatic *needs review* mark, a flag
survives edits and rule re-runs, and only clears when you choose *Mark resolved* (kept in the edit history).
`PUT /api/transactions/{id}/flag` `{"note": "..."}` flags, `DELETE` resolves, `GET /api/transactions?flagged=1` lists.

**Redemptions:** each redemption is paired with the investment entries it repays (Investments → open a holding → *Redemptions*).
The paired principal counts as *redeemed*; whatever came on top counts as *returns* (negative on a loss), which are also part of *income*; the principal never is. A redemption with only
one earlier open entry pairs itself; with several you choose. You can also pair money received *before* the investment it
repays (an advance): none of it counts as returns. Until paired, the whole amount counts as redeemed and none of it as returns.
To date, *Invested* is what is still invested, and fully repaid holdings are listed under **Redeemed**. A date range still shows
what was put in during it. PPF and family holdings are not paired.
`GET /api/investments/{id}/redemptions`, `GET /api/redemptions/{txnId}`, `PUT|DELETE /api/redemptions/{txnId}/pairs`.

**Reports** tab: income, spend, net saved and net invested for one month, an Indian financial year (1 Apr – 31 Mar) or any
custom date range, with a month-by-month table and spend / income by category. Every row opens the transactions behind it.
Totals use the same definitions as Money flow: money sent to a *family* holding is shown on its own, not as invested, redeemed or a return, and money from family booked as income counts as income. The selection is kept in the URL (`/reports?mode=fy&fy=2025`).
`GET /api/period-report?from=YYYY-MM-DD&to=YYYY-MM-DD`, `GET /api/period-report/transactions?from&to&kind=income|spend[&categoryId=n|none][&month=YYYY-MM]`, `GET /api/period-report/bounds`.

**ICICI credit-card PDF** (consolidated statement over several cards): imported as one card account named after the first card (`ICICI Credit Card ••1111`); rows of the other cards carry that card in their cardholder field (`••2222`). The bill is paid once for the total, so one account keeps the payment matching simple. The PDF's text layer has scrambled transaction digits, so the pages are read by OCR and the usual checks (rows vs. statement summary) block any misread. Needs Tesseract on the machine running the backend: `brew install tesseract`. Savings payments narrated `ICICI BANK CREDIT CA…` are linked to the statements automatically. Import the statements oldest first.

**Bulk import:** the Import page accepts several files at once (drop them, or multi-select in the file picker). Each file is uploaded and previewed on its own, so it gets its own import record and its own row in *Import history*, exactly as with a single upload. *Commit N ready files* then commits them one by one, oldest period first; files whose checks fail, or that have nothing new, are left for you to open and review. One file failing never stops the rest.

**PPF statement** (SBI → PPF account → statement, Excel): drop it on the Import page like a bank statement. The HDFC export is recognised by the
`Product : PPF Account` header line and stored as the PPF holding's own ledger (`ppf_entries`), *not* as bank transactions, so a deposit
is not counted twice (it is already the debit in your savings account). The rows go through the same validation (running balance,
counts, totals, closing and clear balance) and re-importing the same or an overlapping statement adds nothing. The preview picks the
holding the statement goes into — the one already carrying the account number, else the holding your bank rows (or a rule) that mention the
account number are linked to — and lets you change it; a new holding is created only if you choose that. On commit the holding gets the
account number, opening date, rate and maturity (1 April, 15 full financial years after the year of opening) and the balance as its value
on the statement date.
In **Investments → PPF** the holding's invested / returns / value now come from the ledger (bank rows linked to it count only when dated
after the latest PPF statement). The PPF panel shows the balance, deposits, interest, effective return, maturity, interest earned so far
this year, a financial-year table that recomputes each 31 March credit from the PPF rule (lowest balance between the 5th and month end) and
checks it against what was credited, deposits made after the 5th and the interest they lost, and a **reconciliation** of every deposit
with the savings-account debit that paid for it: matched by UTR / YONO ref / cheque number, else by amount within 5 days before to 1 day
after; like a self transfer, the paired bank row is then linked to the
holding automatically (as an investment), unless you set its type or holding by hand; "Found, not linked" rows get a *Count as PPF* button, ambiguous ones a pick list, and manual Link / Unlink stick (Automatic undoes
that). Bank rows linked to the PPF holding with no PPF row are listed too. Matching re-runs after every import.
Once a PPF statement has been imported, a bank row whose description carries that PPF account number (e.g. `WDL TFR INB PPF ACCOUNT 0012345678901 …`)
is already linked to the holding in the bank import's preview (type Investment, or Investment redemption for money coming back), before any rule.
PPF interest counts as an investment return (Investments, and Reports' net invested and returns) but never as income (it stays in the PPF account). Returns received in the bank (dividends, interest, redemption gains) are part of income.
`GET /api/investments/{id}/ppf`, `GET|PATCH /api/ppf-imports/{id}` `{"investmentId": n|null}`, `POST /api/ppf-imports/{id}/commit`, `PUT|DELETE /api/ppf-entries/{id}/match` `{"txnId": n}`, `POST /api/ppf-entries/{id}/auto-match`.

**Bills** tab: recurring payments (rent, electricity, phone, insurance, card bills), monthly, quarterly, half-yearly, yearly or
irregular. Quarterly and half-yearly bills cover calendar periods by default (Jan–Mar, Apr–Jun, ... / Jan–Jun, Jul–Dec; other
groupings can be picked) and fall due on a chosen day of a chosen month of the period (V13 `due_month_offset`). A bill belongs to a **receiver** (who you pay), recognised by any of its hints: the payee name the import resolved, text in the
UPI id, or text in the narration / payee / description. One receiver can have several bills (two meters, two flats), told apart by
their amounts (± a tolerance); one payment covering several is split between them in proportion. After every import (and whenever the
tab opens, which also picks up cash entries and type changes) the automatic links are worked out again from all transactions, so
statements imported late, out of order or overlapping land in the right period: a payment counts for the period open on its date (from
10 / 30 / 45 days before the due date for monthly / quarterly / longer bills), or for the unpaid period before it if that one already
has a payment; a missing payment stays visible where it is. Payments that match two receivers, or whose amount fits no bill (or several),
wait under *Needs a decision*. Links and unlinks made by hand are never changed automatically (*Automatic* hands a payment back).
Only debits of type expense, card bill or fee count, plus investments whose amount fits a bill with a fixed amount (insurance premiums tagged to a holding). Two receivers sharing a hint are told apart by amount; linking never changes the transaction, so Money flow and Reports are unaffected.
Periods that fell due after the newest imported transaction show *Not imported yet* rather than *Overdue*. *Find recurring payments*
suggests payees paid in 3+ different months of the last 18. Tables `bill_receivers`, `bill_receiver_hints`, `bills`, `bill_payments`,
`bill_ignored_txns` (V12).
`GET /api/bills`, `GET|PATCH|DELETE /api/bills/{id}`, `POST /api/bills`, `PUT|DELETE /api/bills/{id}/payments/{txnId}` `{"period": "YYYY-MM", "amount": "1200"}`,
`POST /api/bill-txns/{txnId}/automatic|ignore`, `GET /api/bills/review`, `GET /api/bills/discover`, `POST /api/bills/match`,
`POST|PATCH|DELETE /api/bill-receivers[/{id}]`, `POST /api/bill-receivers/{id}/hints` `{"kind": "counterparty|vpa|text", "value": "..."}`, `DELETE /api/bill-hints/{id}`.

**Credit-card statements** (HDFC `.xls` or Scapia `.pdf`, one per card per month): drop one on the Import page like a bank statement. The HDFC export is recognised by the
`Credit Card No.` line and the `Debit / Credit` column; the card becomes an account of kind `credit_card` (made on first import) and the rows become
ordinary transactions of it, so type, category, description and investment tags are edited exactly as for bank rows. The preview checks the statement's own
arithmetic (purchases, credits, opening − credits + purchases = total due, within ₹1 rounding) and a failed check blocks the commit. The card's own
`CREDIT CARD PAYMENT` rows are typed `cc_payment` and cashbacks / reversals `refund`.
**Nothing is counted twice:** a savings-account bill payment that is linked to an imported statement is covered by that statement's itemised rows, so it counts as
neither spend nor invested (`CardCoverage`); only the uncovered part of a payment (an overpayment, or a statement that isn't imported) still stands in for spend, as before.
Card purchases count in the month they were made. A payment is linked automatically when its narration carries the card's masked number
(`IB BILLPAY DR-HDFC92-411111XXXXXX1234`): per card, charges are filled oldest first — what was owed before the first imported statement, then each statement's
purchases + charges − refunds — and a surplus waits for the next statement. Payments made without the card number (UPI to the issuer, CRED) or typed as something
else (e.g. an investment) are only suggested: **Cards → Payments to confirm**, or the card panel on the payment's own row; confirming makes it a card-bill payment
and detaches it from any holding (recorded in the edit history), after which you tag the itemised card rows instead. *Unlink* sticks until *Automatic*.
**Linking by hand** for payments no pattern recognises (different amount, one bill paid in two parts, no card number): on **Cards**, a statement with an unpaid balance has
**Link a payment…** (any savings debit with money left, searchable by narration or amount, optional "any date", and the amount to allocate); on any savings debit's own row,
**Link to a card statement…**. Hand links are locked (re-matching leaves them alone); **Unlink** on a statement's payment undoes them.
`GET /api/card-statements/{id}/payment-options?q=&all=` lists the choices.
**Scapia credit card** (`.pdf` only): drop the monthly statement on the Import page the same way. The preview, checks, commit and
no-double-counting rules are those above. Scapia payments carry no card number, so a card-bill payment whose narration is UPI to
Scapia (`UPI-SCAPIA…`) or to Federal Bank (`FEDERALBANKL…`) is linked automatically.

`GET /api/cards`, `GET /api/card-statements/{id}/transactions` (the rows itemised on one statement; the Cards tab expands them under each statement), `GET /api/card-payments/review`, `POST /api/card-payments/match`, `GET|PUT|DELETE /api/transactions/{id}/card-link` `{"statementId": n, "amountPaise": n, "retype": true}`,
`POST /api/transactions/{id}/card-link/automatic`. Tables `card_statements`, `card_bill_payments`, `card_payment_pairs`, `card_payment_ignored` (V15).

**What an import suggests** (`ImportClassifier`), first answer wins: your own rules; a bill the row matches (classified like that bill's earlier payments); your earlier hand edits of the same payee and UPI id, when the last three agree; the built-in rules. The preview marks rows that came from a bill or from your edits.

`./gradlew test` runs parser, schema/trigger and idempotency tests.

## Not implemented yet

- SBI PDF statements and the SBI Relationship Summary → FD value snapshots (use the SBI Excel export; PPF comes from its own statement).
- Fuzzy NEFT/IMPS self-transfer suggestions, ATM → cash transfers.
- TanStack Table/Query (plain tables and a small race-guarded fetch hook are used instead; a deliberate choice, see `gaps.md` G-FE-01).
- Everything else in `gaps.md` marked Deferred (status table at the top).
