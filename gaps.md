# personal-expense-tracker — Principal Engineer Review & Gap Register

| | |
|---|---|
| **Reviewed** | 2026-12-15, against git `bd41950` plus the uncommitted working tree |
| **Scope** | Backend (Java 21 / Spring Boot 3.3.5 / SQLite / Flyway, ~7.3k LOC main, ~2.1k LOC test, 126 `@Test`), frontend (React 18 / Vite / TS, ~2.7k LOC), migrations V1–V20, README, `plan.md`, `credit-card-import-plan.md` |
| **Goal under review** | *A utility someone else could use to track expenses and investments with no management overhead, with the answers readily available.* |
| **Method** | Static read of every controller, the classify / importers / db / ppf packages, and the core of cards / bills; all migrations; the frontend shell and the Transactions page; mechanical metrics by grep. |
| **Not done** | I did **not** run the tests or the app: the device shell has Java 11, no Gradle, and the repo has no wrapper (itself a finding, G-REPO-04). No dependency CVE scan, no load test. I skimmed `CardPaymentMatcher`, `BillMatcher`, `PpfService` internals and the big frontend pages (`Bills`, `Cards`, `Investments`, `PpfPanel`) but did not read them line by line. Findings are **verified** (traced in code) unless marked *suspected*. |

---

## 0. Status after the Phase 0–2 pass (2026-12-19; frontend and docs follow-up 2026-12-20)

**Java is not compiled in my environment; the owner runs `./gradlew test` and reports.** The full suite passed on 2026-12-20 after fixes to a lost space in two report queries and a backup-name reuse bug. SQL migrations and the money-rule view were verified by replay and equivalence tests; the frontend by lint/typecheck/tests/build. Run `./gradlew test` and report failures. Migrations are now V21–V24.

**Status words:** *Done*; *Partly done* = a first slice shipped, the rest is listed; *Accepted* = I decided not to do the rest and say why (disagree and it reopens); *Needs your decision* = only you can choose; *Deferred* = not done, no decision needed, could be done later.

| Gap | Status | Note |
|---|---|---|
| G-REPO-01 | Deferred | Nothing committed by me; changes are working-tree edits for you to review and commit. |
| G-REPO-02 | Done (2026-12-20) | Decision: the repository will be public. Nothing personal was ever pushed (origin holds only the initial README commit). Personal data is now out of the tree: V5 creates a neutral user 1 (`Me`), V6 keeps only the generic seeded rules, V18 is just the category insert; the removed SQL is saved in the git-ignored `local/` folder. Test fixtures and README examples use synthetic names, numbers and masked cards. A database created before this change has the old checksums for V5, V6 and V18: start once with `TRACKER_FLYWAY_REPAIR=true` (backs up first, then re-records the checksums; verified on a copy of the real database, all 4,570 rows intact). `plan.md`, `credit-card-import-plan.md` and `local/` stay git-ignored. Licence: MIT (added 2026-12-20). |
| G-REPO-03 | Done | `.gitignore` rewritten (secrets, DB files, backups, statements, plans, IDE files). |
| G-REPO-04 | Done | Gradle wrapper 8.14.3 added. |
| G-REPO-05 | Done | CI workflow (`.github/workflows/ci.yml`: backend tests; frontend lint at zero warnings, Prettier check, typecheck, generated-API check, tests, build; gitleaks), ESLint, Prettier applied repo-wide, `.editorconfig`, `.pre-commit-config.yaml` (gitleaks + frontend lint). Files are now in place (2026-12-20); the workflow has not run on GitHub yet. |
| G-REPO-06 | Done | `add_missing_sbi_txn.sql` deleted at your request (2026-12-20). |
| G-REPO-07 | Done | README, `docs/user-guide.md` (monthly routine, undo, backups, users, limits) and five ADRs in `docs/adr/` (money as paise, one SQLite connection, counting rules in one view, local-only API, undoable imports). |
| G-DATA-01 | Done | `ImportRollbackService`, V22 migration, Undo button. Tests pass (owner ran the suite 2026-12-20). |
| G-DATA-02 | Partly done | `POST /api/transactions/missing` adds a visibly manual, flagged row to any of your accounts with a mandatory reason (kept as the review note); idempotent, never touches imported rows; tested. The Transactions page has a **+ Missing bank row** form (account, date, amount, reason required). |
| G-DATA-03 | Accepted | Uncommitted previews and failed uploads are purged after 30 days. `preview_json` is kept after commit on purpose: the import history shows a committed import's rows from it (a few KB each). An account made by a preview that is never committed stays as an empty row. |
| G-DATA-04 | Accepted | A statement with no per-row balance already gets a valid key (empty balance part). I am not removing the balance from keys that have one: it is what tells apart two identical same-day rows with no reference (two ₹100 purchases), and dropping it would merge real transactions. A `dedupe_key_version` column would only be useful with a second key formula; reopen if one is needed. |
| G-DATA-05 | Partly done | `StatementStore`: with `tracker.retain-statements=true` each upload is kept as `~/.expense-tracker/statements/<sha256>` (mode 600, exact bytes, tested). Off by default because the files are plaintext (G-SEC-03). `POST /api/imports/{id}/reparse` re-parses the retained original of a committed bank import and returns the difference against the stored rows (rows it would add or remove; nothing is written; tested). To apply a difference, undo the import and import the file again. Card and PPF imports are not covered yet. |
| G-DATA-06 | Done | `Clock` injected into Bill/Investment/Import/PPF code. |
| G-DATA-07 | Done | `Overrides` helper; guard test blocks new substring searches. |
| G-DATA-08 | Done | Rule JSON cached; malformed rules logged once and match nothing. |
| G-DATA-09 | Partly done | Decision: shared system taxonomy plus per-user categories. V25 rebuilds `categories` with `user_id` (NULL = shared; names unique per user, shared names reserved); verified on a copy of the real database (19 categories, 2,199 categorised rows intact, FK and integrity checks clean). `GET/POST/PATCH/DELETE /api/categories`: you see shared plus your own, edit and delete only your own and only when unused, and cannot attach someone else's category to a transaction or rule (tested). Counterparties and aliases are still global (they are bank-name lookups, not private labels). A **Categories** page lists shared and your own, with add, rename and delete for your own (axe-audited, tested). |
| G-DATA-10 | Deferred | `GET /bills` no longer writes (the UI calls `POST /bills/match`). The whole-user recompute on edit is unchanged and was not measured. |
| G-DATA-11 | Partly done | `TransferMatcher` is now order-independent (verified by the owner's test run): each run drops automatic pairs and re-derives them from all rows (hand links kept), exact-RRN pairs are chosen by id, and group ids are derived from the pair. A debit that had one candidate credit when it arrived is no longer paired if a second candidate arrives later. `TransferMatcherTest` imports 5 rows in all 120 orders and asserts one end state. `CardPaymentMatcher` already rebuilds from scratch each run. Not examined: `InvestmentLinker`, `RedemptionPairing`, and the README's "import ICICI oldest first" advice. |
| G-DATA-12 | Accepted | INR-only is now an explicit decision (ADR 6): importers must refuse other currencies; adding one needs a currency-carrying money type first. |
| G-SEC-01 | Needs your decision | `X-User-Id` is mandatory and unknown users get 400, but there is no authentication. That is acceptable only while the app is local (ADR 4); any hosting or second device needs a login design first. |
| G-SEC-02 | Done | `LocalOnlyFilter`: loopback Host/Origin only. |
| G-SEC-03 | Partly done | Decision: rely on FileVault for the live database (documented in the user guide), and encrypt what leaves the live file. With `TRACKER_BACKUP_PASSPHRASE` set, every backup is stored as `.db.enc` (AES-256-CBC, PBKDF2-SHA256 600k rounds, openssl-compatible; the plain copy is removed; `restore-backup.sh` opens it; tested incl. against real `openssl`). Not done: keyed HMAC for `account_number_hash` (changing it re-keys every account and import and breaks dedupe; needs a data-repair task per ADR 7) and an encrypted SQLite driver (new native dependency I cannot verify). |
| G-SEC-04 | Done | `UploadLimits`: PDFs over 200 pages and statements over 50,000 rows are refused with a clear message; POI zip-bomb limits set explicitly; uploads capped at 20 MB; OCR already has a timeout. A wall-clock timeout on parsing was considered and not added: Java cannot stop a CPU-bound parser safely, so it would only hide the problem, and the limits bound the work. |
| G-SEC-05 | Done | Frontend: Vite 6, Vitest 4, react-router 7, `npm audit` clean. `.github/dependabot.yml` (weekly Gradle, npm and Actions updates, grouped) makes backend bumps arrive as reviewable PRs with CI behind them; I did not bump them blind. Placed at `.github/dependabot.yml` (2026-12-20). |
| G-ARCH-01 | Done | Accounts, transactions, bills, investments, redemptions and both reports moved out of controllers into services (`AccountRepository`, `TransactionQueries`, `TransactionCommands`, `BillService`, `InvestmentService`, `RedemptionService`, `ReportService`, `PeriodReportService`) that take the user id explicitly; controllers are one-line adapters. `UserService` and `StatusService` (typed records) now hold the User and Status SQL; no controller touches `JdbcClient` any more. Backend suite passes (2026-12-20). |
| G-ARCH-02 | Partly done | Typed records replace `Map<String,Object>` for accounts, categories, the whole transaction API, both reports and the investments API (`AccountRepository`, `TransactionQueries`, `TransactionCommands`, `ReportService`, `PeriodReportService`, `InvestmentService`; same wire format; covered in `HttpContractTest`). The partial-update `PATCH /transactions/{id}` keeps a map body on purpose (missing key vs null value). Redemptions typed. OpenAPI via springdoc at `/api/openapi` with a snapshot test against `docs/openapi.json` (required/nullable and unwrapped fields filled in from the records; `frontend/src/api-types.gen.ts` is generated from it by `npm run gen:api`, checked by `npm run check:api`; `types.ts` already aliases the report and money-flow shapes to it). Bills, cards, imports and PPF are now typed too (`BillViews`, `CardPaymentMatcher.*View` records, `ImportViews`, `PpfViews`; same field names, but a field that used to be absent is now `null`; the import preview is a sealed `ImportPreview` = `BankImportPreview` | `PpfImportPreview`; partial-update bodies for bills and receivers and `PATCH /imports/{id}/rows/{n}` keep a map body on purpose). Compiled and run on 2026-12-20: suite passes, `docs/openapi.json` regenerated, `ImportPreview` is a `oneOf` and `CardLinkView.isCardBill` is serialised under that name. Status, user, flow-transaction, drill-row, valuation, backup and rollback-impact shapes in `types.ts` now alias the generated schemas (fields that can be null were marked `@Nullable` in the records; MoneyFlow tolerates a null amount). Card link/review, import check/history and PPF bank/candidate/ledger shapes now alias the generated schemas too. Holdings, transaction detail, bill periods/hints/receivers/payments/candidates/discoveries, redemption detail and edits now alias the generated schemas too. What stays hand-written has no generated twin or is deliberately page-shaped: import preview rows (the generated `ImportPreview` is a `oneOf`, the page edits rows in place), PPF summary, the bill list/detail shapes (the generated `BillListItem`/`BillDetail` are different views), and small UI-only shapes. After any API change: `scripts/check.sh --update-api`, then `npm run gen:api` in frontend/. |
| G-ARCH-03 | Done | `v_txn_effect` (Money flow, Reports) and `v_holding_txn` (V24, Investments) are the single definitions. Both proved equal to the old SQL on random ledgers, including loss redemptions, card-covered payments, family and PPF holdings. |
| G-ARCH-04 | Done | Parsers are injected Spring beans, ordered with `@Order`. |
| G-ARCH-05 | Partly done | FD banks and brokers (the `HDFC FD` / `FD THROUGH MOBILE-` / `ZERODHA` knowledge in `InvestmentLinker`) are now data: bundled `institutions/default.json` with identical behaviour, replaceable by your own file via `TRACKER_INSTITUTIONS_FILE` (validated at start-up, tested). The personal rules and names are out of the migrations (G-REPO-02). Not done: UPI-handle regexes in `CounterpartyService`; a documented way to load your own rules from `local/` on a fresh install. |
| G-ARCH-06 | Done | `TxnType` enum is the source of truth (`TxnTypes` derives from it); `TxnTypesSyncTest` fails if the DB CHECK in V1, `api.ts` `TXN_TYPES` or `types.ts` `TxnType` drift from it. The SQL fragments that name types are still literals (they sit in the effect views, which tests cover). |
| G-ARCH-07 | Accepted | The import, PPF and card-import services take the user id explicitly and no longer depend on the HTTP request. Controllers keep `CurrentUser`, which is the normal place for it; the rest belongs to G-ARCH-01. |
| G-ARCH-08 | Deferred |  |
| G-ARCH-09 | Done | Policy written as ADR 7: migrations change schema; data repairs are named, dry-runnable, backed-up maintenance tasks from V25 on. The older data migrations stay as they are (editing them breaks checksums). |
| G-PERF-01 | Accepted | V21 indexes added. A denormalised `transactions.user_id` was not needed: see G-PERF-04's measurements. |
| G-PERF-02 | Done | Rules, bills, hints and hand-edit history are read once per import (`ImportClassifier.Session`, proved identical to the old per-row query), and the duplicate check is one `IN (...)` query per 500 rows (`ExistingKeys`) instead of one per row. |
| G-PERF-03 | Accepted | One connection stays (ADR 2). G-PERF-04 measured Money flow at 0.9 s for 400k rows and reports in tens of ms, so no screen waits on another in practice; a second pool adds WAL visibility and transaction-boundary risks for no measured gain. The one long-running request (OCR) is bounded by its 90 s timeout. Reopen if a measurement shows requests queueing. |
| G-PERF-04 | Done | `scripts/bench_reports.py`: Money flow over all months takes about 0.11 s at 67k rows and 0.9 s at 400k rows (user 1 has 300k of them); period reports 70 ms and one holding 2 ms at that size. Linear, indexes used. |
| G-PERF-05 | Done | Limit clamped to 1–500, offset ≥ 0. |
| G-OPS-01 | Done | `BackupService`: verified backups, daily and pre-migration, pruning, restore script. |
| G-OPS-02 | Accepted | `GET /api/status` and import-lifecycle log lines cover what a single-user local tool needs. Actuator and structured logging would add dependencies I cannot verify here, for no visible benefit. |
| G-OPS-03 | Done | Handlers for bad dates, bad types, bad JSON, upload size, and a logged 500. |
| G-OPS-04 | Partly done | `./gradlew bootRun -PbundleUi` builds the React app and serves it, with deep-link fallback, from port 8080 (smoke-tested). The status line now warns when Tesseract is not installed (`ocrAvailable` in `GET /api/status`; tested, 2026-12-20). Still missing: `jpackage`/Docker installer, launchd agent, auto-picked port. |
| G-TEST-01 | Done | `ImportEndToEndTest` (passes). |
| G-TEST-02 | Done | `CrossUserIsolationTest` (passes): transactions, holdings and bills of user 1 give 404 for every by-id read and write by user 2, lists and reports are empty for user 2, and the owner still sees them. Import isolation is in `ImportEndToEndTest`. |
| G-TEST-03 | Done | `MoneyRulesInvariantTest` and the SQL-level equivalence harness. |
| G-TEST-04 | Done | `HttpContractTest` (MockMvc through the real filter chain and error handler): missing/unknown/garbage user, foreign Host/Origin, bad number/date/JSON/path id, 404, unrecognised upload, limit clamp. Passes. |
| G-TEST-05 | Done | `SyntheticStatements` generates valid HDFC-style .xls files of any size; a 120-row generated statement runs the whole path (import, commit, re-import no-op, rollback). `docs/adding-a-bank.md`. Only HDFC is generated so far. The ICICI tests run on OCR text, not the binary, so they need no Tesseract skip marker (checked 2026-12-20). |
| G-TEST-06 | Done | Vitest + Testing Library: 47 tests passing (api, components, confirm dialog, routing, Money flow, add-user, an axe-core accessibility audit of every page). |
| G-PROD-01..05, 07..09 | Deferred | Phase 3+ features, not in scope of this pass. |
| G-PROD-06 | Partly done | Money flow exports to CSV for the chosen period (formula-safe, opens in Excel). `GET /api/export` returns everything the user owns as one JSON document (tested), with an **Export all data (JSON)** button in the status line. OpenAPI is done (G-ARCH-02). The Transactions page has an **Export CSV** button that downloads every row matching the current filters (all pages). Still missing: CSV import wizard. |
| G-PROD-10 | Partly done | An empty Accounts page shows a getting-started checklist and a **Try it with sample data** button (`POST /api/users/demo`: a separate demo user with six months of invented entries; tested). Still missing: guided account setup wizard. |
| G-PROD-11 | Partly done | A status line under the nav (newest data, last backup age, rows to review). The Data Health Center (F10) is not built. |
| G-FE-01 | Accepted | No `any` left (lint enforces it), all page responses typed in `types.ts`, errors through `errMsg`, race-guarded `useApi`. TanStack Query was not adopted: the hook covers what the pages need and the library would be a new dependency touching every page. |
| G-FE-02 | Done | See G-REPO-05, G-TEST-06. |
| G-FE-03 | Done | No browser dialogs remain: an accessible confirm dialog (focus, Escape, Tab loop, focus restored) replaces `window.confirm`, and the add-user form replaces `prompt`. An axe-core test audits all 8 pages, empty and with data; it found and I fixed unlabelled inputs, empty table headers and an invalid `aria-expanded` on rows. Not covered: colour contrast (jsdom cannot compute it), real screen-reader testing, and states that need a live preview. |
| G-FE-04 | Partly done | Money flow has an income-vs-spend line chart with a text summary for screen readers. Still missing: category breakdown, net-worth trend, coverage calendar. |

## 1. Verdict

**This is an unusually careful ledger engine wrapped in a tool that only its author can operate.**

The hard part — turning messy Indian bank statements into trustworthy, non-double-counted numbers — is done with real discipline. The gaps are all on the other side of that engine: how data gets *in* (manual, per file), how answers get *out* (eight tabs of tables, no "where do I stand?"), how safe it is to *change* (no CI, almost no DTOs, money rules copy-pasted across SQL strings), and how much of the author's life is baked into the product.

Three structural reasons it is not yet a utility for "someone":

1. **Every step is pull-based and manual.** Download statement → type password → upload → review preview → commit → resolve review rows → hand-link transfers/card payments/redemptions → hand-enter investment values. Nothing runs without you.
2. **The author is hard-coded into it.** Migrations seed the author's name, bank accounts, family members, local shops; Java hard-codes `HDFC FD`, `Zerodha`, a macOS `brew` hint; "user 1" is the default everywhere.
3. **Maintainability debt is compounding in the *shape* of the code:** 348 `Map<String,Object>` in main code, 0 request/response DTOs, 200 `any` in the frontend, business rules living inside controllers and SQL string constants, zero CI, zero frontend tests. Every new feature currently makes the next one more expensive.

### Top 10, in the order I would fix them

| # | ID | Gap | Sev | Effort |
|---|----|-----|-----|--------|
| 1 | G-REPO-01 | Source is **not under version control** (only `README.md` is tracked) | P0 | S |
| 2 | G-REPO-02 | Personal financial/family data would be published by the first `git push` | P0 | S |
| 3 | G-OPS-01 | Backups are a manual button, same disk, no restore, none before migrations | P1 | M |
| 4 | G-DATA-01 | No way to roll back a committed import (DB triggers forbid the alternative) | P1 | M |
| 5 | G-SEC-02 | Any web page can POST to `127.0.0.1:8080` as user 1 (no preflight, default user) | P1 | S |
| 6 | G-ARCH-03 | The core money rules ("counts as income/spend/invested, never twice") are defined in 5 places with "keep in sync" comments | P1 | M |
| 7 | G-ARCH-02 | `Map<String,Object>` everywhere, no DTOs, no API contract | P1 | L |
| 8 | G-TEST-01/02 | The import pipeline and the multi-user boundary are essentially untested; no CI | P1 | M |
| 9 | G-PROD-01 | No zero-touch ingestion — the single biggest source of "overhead" | P1 | L |
| 10 | G-PROD-03 | Investments are cost-basis only: no prices, no XIRR, no net worth | P1 | L |

**Severity:** P0 = fix before anything else (data loss / disclosure) · P1 = blocks the goal or is a real risk · P2 = should fix, will hurt at scale or on handover · P3 = polish.
**Effort:** S ≤ 1 day · M ≈ 2–5 days · L ≈ 1–3 weeks.

---

## 2. What is genuinely good (protect these in every refactor)

1. **Money is `long` paise end to end**, parsed through `BigDecimal` (`Money`), with the `Double.toString` trick for spreadsheet cells. No float arithmetic on money.
2. **Bank facts are immutable at the database layer**: `trg_lock_bank_rows` / `trg_no_delete_bank_rows` make amounts, dates and narrations read-only; only *interpretation* (type, category, description, links) is editable, and every edit is recorded in `transaction_edits`.
3. **Import is validated before it can commit**: running-balance chain, Dr/Cr counts, totals vs. the statement's own summary (`StatementValidator`); a failed check blocks commit. Commit is a conditional status flip inside one transaction, so a double-click runs once.
4. **Idempotent by construction**: file SHA-256 + per-row dedupe keys + `ON CONFLICT DO NOTHING`; re-importing overlapping statements adds nothing. The leading-zero RRN normalisation (HDFC xls vs pdf) shows real attention to field reality.
5. **The domain thinking is deep**: card-statement coverage (`CardCoverage`) so a card payment and its itemised rows are never both counted; self-transfer pairing that refuses ambiguous matches; redemption principal-vs-return split; PPF recomputation from first principles. These are the parts a naive tracker gets wrong.
6. **Ownership checks are applied consistently** (`requireOwn`, `a.user_id = ?`, `ownEntry`, `ownsImport`) — I traced Transactions, Investments, Redemptions, PPF and Imports end to end and found no missing check (Bills and Cards were spot-checked, not exhaustively). Dynamic SQL is built only from constants/whitelists (sort direction, `BANK_EDITABLE`, `CELL_FILTERS`); I found no injection path.
7. **Learning only from human edits** (`ImportClassifier`: "a wrong suggestion never reinforces itself") is the right call and worth keeping when classification gets smarter.
8. **Local-first, loopback-bound** (`server.address: 127.0.0.1`), Flyway-managed schema, README that documents behaviour and endpoints.

---

## 3. Gap register

### 3.1 Repository, privacy and release hygiene

**G-REPO-01 — Source is not under version control** · P0 · S
*Evidence:* `git ls-files` returns only `README.md` (one commit, `bd41950`). `backend/`, `frontend/`, `plan.md`, `credit-card-import-plan.md` are untracked; the README itself has 123 uncommitted lines.
*Impact:* ~10k LOC with no history, no review trail, one disk failure from gone.
*Fix:* Commit now in logical, reviewable commits (build files → backend → migrations → frontend → docs). Add `.DS_Store` to `.gitignore` first. Do this **after** G-REPO-02's audit.

**G-REPO-02 — Personal financial and family data is about to be published** · P0 · S
*Evidence:* `origin` is `github.com/mihirmak/personal-expense-tracker` (visibility unknown to me). Tracked-to-be content includes: `V5__multi_user.sql` (author's full name, own-name prefix), `V2` (author's bank accounts and last-4s), `V6__rules_from_review.sql` (named family members, masked card/account fragments, the author's regular local merchants), `plan.md` / `credit-card-import-plan.md` (real statement totals, PPF/FD balances, employer name in a narration example, an account number, RRNs, "checked against your database" sections), and root-level `add_missing_sbi_txn.sql` (a real RRN, dedupe key and row ids).
*Impact:* Irreversible disclosure of finances and relatives' names the moment it is pushed to a public repo; scrubbing history later is painful.
*Fix:* (1) Before the first commit, move personal seeds out of migrations into an untracked `local/` seed (see G-ARCH-05); (2) replace real figures in docs with synthetic ones; (3) delete `add_missing_sbi_txn.sql` (see G-DATA-02); (4) add `gitleaks` as a pre-commit hook and CI step; (5) if the repo should be public, say so explicitly and re-audit; otherwise confirm it is private.

**G-REPO-03 — `.gitignore` is incomplete** · P2 · S
*Evidence:* No `.DS_Store` (one is present), `*.tsbuildinfo` (one is present), `.idea/`, `.env.*`, `backups/`. `backend/build/` and `.gradle/` are ignored (good).
*Fix:* Add them; keep the existing `*.pdf *.xls *.xlsx *.csv *.db` rules (they protect against committing statements).

**G-REPO-04 — No Gradle wrapper; build is not reproducible** · P1 · S
*Evidence:* No `gradlew` / `gradle/` in `backend/`; README says "or `./gradlew bootRun` after `gradle wrapper`". Toolchain pins Java 21; this machine's shell has Java 11 and no Gradle, so I could not run the suite.
*Fix:* `gradle wrapper`, commit it; add toolchain auto-provisioning (foojay resolver) so a clean machine builds with one command.

**G-REPO-05 — No CI, no lint, no formatting, no pre-commit** · P1 · S
*Evidence:* No `.github/`, no Makefile/Docker; no Spotless/Checkstyle/Error Prone on the backend; frontend has an `eslint-disable` comment but no ESLint or Prettier installed.
*Fix:* GitHub Actions: `./gradlew test`, `npm ci && npm run build`, gitleaks, dependency review. Add Spotless + Error Prone; ESLint (react-hooks) + Prettier.

**G-REPO-06 — Ad-hoc SQL patch script with hard-coded ids at repo root** · P2 · S
*Evidence:* `add_missing_sbi_txn.sql` hand-inserts a bank row ("run with the backend stopped").
*Why it matters:* it is a symptom — the product has no supported way to add a missing bank row or undo an import (G-DATA-01/02), so the author edits the DB by hand, bypassing the dedupe/validation guarantees.

**G-REPO-07 — Docs: one dense README, stale plans** · P2 · S
*Evidence:* README mixes user guide, API reference and design rationale in long paragraphs. `plan.md` still says "single user", "reports are a later phase" — both false now; there is no marker that it is historical.
*Fix:* Short README (what / why / quickstart / screenshots); `docs/user-guide.md`; `docs/adr/` for decisions (extract the "Decisions made" section of `plan.md`); API reference generated from OpenAPI (G-ARCH-02). Mark the plans as historical.

### 3.2 Data integrity and correctness

**G-DATA-01 — A committed import cannot be rolled back** · P1 · M
*Evidence:* `trg_no_delete_bank_rows` aborts any delete of imported rows with the message "roll back the whole import instead", but no rollback exists (README: "rolling back a committed import" is under *Not implemented yet*). `add_missing_sbi_txn.sql` shows the manual workaround.
*Impact:* Wrong account selected, a parser bug that still passes validation, or a bad statement → the only remedy is restoring a backup (which has no restore flow, G-OPS-01).
*Fix:* `POST /api/imports/{id}/rollback` that, in one transaction, removes the import's rows and everything derived from them (transfer groups, `bill_payments`, `card_bill_payments`, PPF matches, redemption pairs), writes an audit row, and shows an impact preview first. Let the delete trigger pass only when a `rollback_in_progress` marker row exists, so the guard stays in force otherwise.

**G-DATA-02 — No supported way to add a missing bank row** · P2 · M
*Fix:* "Add missing transaction" creates a `manual` row with a mandatory reason, visibly marked and counted by reconciliation checks — never mutating the bank-import rows.

**G-DATA-03 — Preview is not side-effect free; previews are never purged** · P1 · M
*Evidence:* `ImportService.upload` → `resolveAccount` inserts a new account and claims account hashes before the user confirms; `upload` deletes the prior failed import. `statement_imports.preview_json` (every row, full narration) stays forever after commit.
*Impact:* abandoned previews leave orphan accounts; DB grows with duplicated PII.
*Fix:* make preview a pure computation (or write to a staging table), create/claim the account at commit, and null `preview_json` on commit (keep counts and checks).

**G-DATA-04 — Dedupe key is coupled to the running balance** · P2 · S
*Evidence:* `DedupeKeys.of(..., long balanceAfterPaise, ...)`; `ImportService.commit` does `((Number) r.get("balanceAfterPaise")).longValue()` — NPE for any export without a per-row balance (common for card, wallet, broker and many other banks' exports). The key format has already changed twice (migrations V8, V14), which is the smell.
*Fix:* a per-importer `DedupePolicy` (see G-ARCH-04) and a `dedupe_key_version` column so key changes are explicit and testable.

**G-DATA-05 — Source statements are not retained** · P2 · M
*Evidence:* only `file_sha256` and `parser_version` are stored.
*Impact:* a parser fix can't be applied retroactively; no audit of what was parsed from what.
*Fix:* optional content-addressed, encrypted `statements/` store plus a `reparse` that shows a diff against committed rows before applying.

**G-DATA-06 — Time is read from the system clock in business code** · P2 · S
*Evidence:* `LocalDate.now()` / `Instant.now()` in `BillController.list`, `InvestmentController.add`, `PpfMath`, `ImportService.commit`, `PpfService`, `BackupController`. Server time-zone ≠ user time-zone is a latent off-by-one around midnight (user is IST).
*Fix:* inject `java.time.Clock` and a configured `ZoneId` (default `Asia/Kolkata`); tests pin the clock.

**G-DATA-07 — "User overrode this field" is a substring search in a JSON-in-TEXT column** · P2 · S
*Evidence:* `instr(user_overridden_fields, '"txnType"') = 0` in `TransferMatcher`, `RuleEngine`, `InvestmentLinker`, `ImportClassifier` and migrations V17/V18 (15+ sites).
*Why it matters:* this flag *is* the trust guarantee ("automation never undoes your edit"). A typo in one literal silently breaks it, with no compiler or test to notice.
*Fix:* a `transaction_overrides(txn_id, field)` table (or bitmask) behind a single `Overrides` helper with named constants.

**G-DATA-08 — Rules are JSON parsed per rule per row; malformed rules fail silently** · P2 · S
*Evidence:* `RuleEngine.matches` re-parses `match_json` with Jackson for every rule on every row and `catch (Exception) { return false; }`.
*Fix:* typed `RuleCondition` validated on write; log (don't swallow) on bad data; compile once per import.

**G-DATA-09 — Categories and counterparties are global, not per user** · P2 · M
*Evidence:* `V5` scoped accounts/investments/rules to users but `categories`, `counterparties`, `counterparty_aliases` have no `user_id`. `CounterpartyService.merge` and alias resolution operate across users; `BillController.insertHint` validates a counterparty id against the global table (an id oracle across users). There is no API/UI to add, rename or merge categories.
*Fix:* decide the model — shared taxonomy + per-user overrides, or per-user — and enforce it in schema.

**G-DATA-10 — Derived state is recomputed for the whole user on every edit, and a GET writes** · P2 · M
*Evidence:* `TransactionController.patch` → `linker.run(user)` + `RedemptionPairing.autoPair` + `transfers.run(user)` scanning all the user's rows; `commit` runs five matchers; `BillController.list` (`GET /api/bills`) calls `matcher.run` inside a write transaction. `RedemptionPairingStartup` mutates data on every boot.
*Fix:* make matchers incremental (scope by import id / txn ids), run them as an explicit reconcile step, keep GETs pure, move the startup pairing into a migration or a logged maintenance task.

**G-DATA-11 — Statement-order dependence** · P3 · S
*Evidence:* README: ICICI statements must be imported "oldest first"; card-payment filling is "oldest first" per card.
*Fix:* make reconcilers order-independent (idempotent re-run over the full set) and add a test that permutes import order and asserts identical end state.

**G-DATA-12 — INR is assumed** · P3 · S
*Evidence:* `accounts.currency` exists but nothing reads it; all sums are single-currency.
*Fix:* document INR-only, or carry currency in the money type before any foreign account is added.

### 3.3 Security and multi-user

**G-SEC-01 — "Authentication" is a client-chosen header; multi-user has no privacy** · P1 · S
*Evidence:* `CurrentUser.id()` trusts `X-User-Id`, defaults to user 1; `GET /api/users` is open; the UI stores the id in `localStorage`.
*Impact:* fine for one person, but multi-user is a headline feature and `server.address: 127.0.0.1` means family members share one machine/browser — and can open each other's finances by switching the dropdown.
*Fix:* per-user passphrase/PIN → server session (HttpOnly, SameSite=Strict cookie); `/api/users` returns names only before login; idle lock.

**G-SEC-02 — Cross-site requests can drive the local API** · P1 · S
*Evidence:* with the header absent the request runs as user 1, so cross-origin "simple" requests (no custom header → no preflight) succeed: `POST /api/backup`, `POST /api/imports/{id}/commit`, `POST /api/transactions/match-transfers`, multipart `POST /api/imports`. No `Host`/`Origin` validation, so DNS rebinding could also read responses.
*Fix (cheap):* make `X-User-Id` (or the session cookie + CSRF token) **mandatory** — a custom header forces a preflight, which the server (no CORS config) refuses; reject unexpected `Host`/`Origin`.

**G-SEC-03 — Data at rest is unencrypted and weakly pseudonymised** · P1 · M
*Evidence:* one plaintext SQLite file with every transaction and narration; backups beside it; `account_number_hash` is an unsalted SHA-256 of a 9–16 digit number (brute-forceable in seconds).
*Fix:* state the FileVault/disk-encryption assumption in the README; encrypt backups (e.g. `age`); use a per-install keyed HMAC for account hashes; evaluate an encrypted-SQLite driver.

**G-SEC-04 — Untrusted-file parsing hardening** · P2 · S · *(verify)*
*Evidence:* uploads up to 20 MB are parsed by POI and PDFBox; ICICI import shells out to Tesseract (the command is built without a shell and with a temp-file argument — good — and has a 90 s timeout).
*Fix:* confirm POI zip-bomb limits and PDFBox memory limits are set, cap pages/rows, run parsing off the request thread with a hard timeout.

**G-SEC-05 — Dependencies are behind and unmonitored** · P2 · S
*Evidence:* Spring Boot 3.3.5 (3.3.x is, to my knowledge, past its open-source support window — verify on spring.io), POI 5.3.0, PDFBox 3.0.3, sqlite-jdbc 3.46.1.3, Vite 5.4, React 18; no Dependabot/Renovate.
*Fix:* Renovate + upgrade Boot to a supported line; add an OWASP/`osv-scanner` job.

### 3.4 Architecture and maintainability

**G-ARCH-01 — Business logic and SQL live in controllers** · P1 · L
*Evidence:* `BillController` 690 lines, `TransactionController` 376, `InvestmentController` 268 (≈100 lines of SQL assembled from string constants), `ReportController` / `PeriodReportController` build reporting SQL inline. Controllers hold `JdbcClient` and `TransactionTemplate` directly. "Phase-1 sanity views" (`/sanity`, `/money-flow`) are still production endpoints.
*Impact:* violates single-responsibility and dependency-inversion; logic is testable only through HTTP+DB; nothing is reusable by a background job (needed for G-PROD-01).
*Fix:* package-by-feature modules (`ingestion`, `ledger`, `classification`, `reconciliation`, `investments`, `reporting`, `bills`, `platform`), each with `web` / `app` / `domain` / `persistence`; controllers become ~10-line adapters. Migrate one feature at a time (strangler), behind characterisation tests.

**G-ARCH-02 — Stringly-typed everywhere; no API contract** · P1 · L
*Evidence:* **348** `Map<String,Object>` occurrences in main code, **0** record DTOs under `api/`, casts like `((Number) r.get("x")).longValue()` throughout; **200** `any` in the frontend; `README` is the only contract.
*Impact:* a renamed column breaks at runtime on one screen; no validation layer; frontend/backend drift is invisible.
*Fix:* Java records for requests/responses and row models (`@Valid`); `springdoc-openapi` → `openapi-typescript` generated frontend types; a CI contract check. Do it per endpoint, starting with `/transactions`.

**G-ARCH-03 — The core money rules have no single definition** · P1 · M
*Evidence:* "what counts as income / spend / invested / redeemed / returns / family" is re-expressed in `ReportController.FLOW_FILTERS`, `PeriodReportController.sums()`, `InvestmentController.LIST` + `CELL_FILTERS`, `RedemptionPairing` and `CardCoverage` constants — with comments such as "keep in sync with moneyFlow()". `ReportController.moneyFlow` patches SQL by `String.replace("/*FAM*/", …)`.
*Impact:* the one rule that makes the numbers trustworthy ("counted exactly once") can drift silently between the Money-flow tab, Reports and Investments.
*Fix:* one SQL view `v_txn_effect(txn_id, user_id, date, income_paise, spend_paise, invested_paise, redeemed_paise, returns_paise, family_paise, …)` where each column is defined once; every report is a `SUM … GROUP BY` over it. Add invariant tests: each transaction lands in exactly one bucket (or an explicit "uncounted" one that must be empty in fixtures); Money-flow totals = Reports totals = Investments totals on randomised ledgers.

**G-ARCH-04 — Adding a bank means editing `ImportService`** · P2 · M
*Evidence:* `ImportService` is 391 lines with 13 constructor dependencies and hard-coded `List.of(new HdfcXlsParser(), new SbiXlsxParser())`; card, Scapia, ICICI and PPF are `if` chains in `upload`; `DedupeKeys.narrationFor` special-cases `"HDFC".equalsIgnoreCase(bank)`; `FormatDetector` and `StatementValidator` know individual banks. This is an Open/Closed violation, and the product's main growth axis.
*Fix:* a `StatementImporter` SPI — `supports(doc)`, `parse(doc)`, `validate(parsed)`, `dedupePolicy()` — discovered as Spring beans; a shared golden-file contract test every importer must pass (parse → validate → commit → re-import is a no-op).

**G-ARCH-05 — The author's institutions and people are hard-coded** · P2 · M
*Evidence:* `InvestmentLinker` (`"FD THROUGH MOBILE-"`, `"HDFC FD "`, `%ZERODHA%`), `maturedFd` (`name LIKE 'HDFC FD %'`), `CounterpartyService` UPI-handle regexes, seeded rules for named local merchants and relatives, `UserController` / `V5` default user.
*Fix:* data-driven **rule packs** (YAML/JSON, per user or per locale) for institution and merchant knowledge; Java contains mechanisms, not facts. Ship a neutral default pack; keep personal packs untracked.

**G-ARCH-06 — `txn_type` is an overloaded string repeated across SQL, Java and TS** · P2 · M
*Evidence:* the nine type literals appear in dozens of SQL fragments, `TxnTypes`, the DB `CHECK`, and the frontend `TXN_TYPES`; the type simultaneously encodes cash-flow nature, accounting treatment and link semantics.
*Fix:* one Java `enum` as source of truth, exported to the OpenAPI schema (hence TS), referenced from the effect view (G-ARCH-03).

**G-ARCH-07 — Request-scoped state leaks into the domain** · P2 · M
*Evidence:* `CurrentUser` reads `RequestContextHolder` and is injected into deep services (`ImportService`, `PpfService`) while other services (`TransferMatcher.run(userId)`) take the id explicitly — two conventions.
*Impact:* anything running outside a request (folder watcher, scheduler, CLI) cannot call these services — this is a hard blocker for G-PROD-01.
*Fix:* services take an explicit `UserId`; only controllers resolve it.

**G-ARCH-08 — Frontend structure** · P3 · M
*Evidence:* pages of 400–540 lines mixing fetching, state and markup; `Transactions` imports `CardLink` from the `Cards` page; repeated table/badge/filter patterns, inline styles, constants duplicated from the backend.
*Fix:* shared `components/` (DataTable, MoneyCell, Badge, FilterBar), feature folders, generated types.

**G-ARCH-09 — Data fixes shipped as migrations** · P3 · S
*Evidence:* V7 (`reapply_rules`), V17, V18 rewrite user rows; V8/V14 re-key dedupe values in Java.
*Fix:* policy — migrations change schema; data repairs are named, dry-run-able, logged maintenance tasks run against a backup first.

### 3.5 Performance and scalability *(fine today; flagged before multi-year data and bulk imports)*

**G-PERF-01 — Missing indexes and an expensive tenancy predicate** · P2 · S
*Evidence:* `transactions` is indexed on date, RRN, transfer group, flagged, card statement only. Nearly every query filters `account_id IN (SELECT id FROM accounts WHERE user_id = ?)` and then date; `investment_id`, `category_id`, `txn_type`, `import_id`, `counterparty_id` and `(account_id, txn_date)` are unindexed.
*Fix:* migration adding `(account_id, txn_date)`, `(investment_id)`, `(category_id)`, `(import_id)`, partial `(needs_review)`; denormalise `user_id` onto `transactions` (trigger-maintained) so scoping is a plain column filter and can be enforced structurally (G-TEST-02).

**G-PERF-02 — Import preview is N+1** · P2 · M
*Evidence:* per row: a dedupe `SELECT`, `rules.ownRule` + `rules.classify` (each reloads all rules and parses JSON per rule), `bills.hints(userId)` / `bills.bills(userId)`, PPF and FD lookups. A year-long statement is thousands of queries.
*Fix:* load rules/hints once per import, pre-compile conditions, batch the dedupe lookup.

**G-PERF-03 — One connection serialises everything** · P2 · M
*Evidence:* `DbConfig`: `setMaximumPoolSize(1)`. A commit (five matchers) or `GET /bills` (write tx) blocks all other requests; OCR (≤6 pages × 90 s) is in the request path.
*Fix:* WAL allows concurrent readers — one writer connection + a small read-only pool; keep write transactions short; run OCR/imports as async jobs with progress.

**G-PERF-04 — Reporting uses correlated sub-selects per row** · P3 · M
*Evidence:* `CardCoverage.COVERED` and the nested-`NOT EXISTS` `valid_redemption_pairs` view inside `SUM(CASE …)`.
*Fix:* resolved by the effect view (G-ARCH-03); add a perf test on ~200k synthetic rows with a target (e.g. report < 200 ms).

**G-PERF-05 — Pagination edge cases** · P3 · S
*Evidence:* `TransactionController.list`: `Math.min(Integer.parseInt(limit), 500)` has no lower bound, and SQLite treats `LIMIT -1` as unbounded; `COUNT(*)` plus a second `flaggedCount` query on every call.
*Fix:* clamp to `[1, 500]`; keyset pagination for the long list.

### 3.6 Reliability, operations and observability

**G-OPS-01 — Backup is a button, not a safety net** · P1 · M
*Evidence:* `BackupController` runs `VACUUM INTO` on demand into `~/.expense-tracker/backups/` (same disk, no retention, no integrity check, no restore path). Flyway runs 20 migrations — including table rebuilds (V4, V5) and Java re-keying (V8, V14) — **on boot against the only copy**.
*Fix:* automatic copy before any pending migration; daily scheduled backup with retention (7 daily / 4 weekly); `PRAGMA integrity_check` on each; encrypted copy to a user-chosen folder (iCloud/Drive); a tested `restore` flow.

**G-OPS-02 — Almost no logging, no audit, no health** · P2 · S
*Evidence:* one log statement in the entire backend; no import audit trail; no health endpoint.
*Fix:* structured logs for the import lifecycle and each matcher run (counts, duration); `/api/status` (version, last import per account, DB size, migration level); Actuator health.

**G-OPS-03 — Error handling covers three exception types** · P2 · S
*Evidence:* `ApiExceptionHandler` handles `ImportException`, `IllegalArgumentException`, `DataAccessException`. Not handled → default 500: `DateTimeParseException` (`addCash`, `addValuation`, `contribute`, `terms` call `LocalDate.parse` on raw input), `LocalDate.parse(null)` NPE on a missing `date`, `ArithmeticException` from `Money.parse` (`longValueExact`), `ClassCastException`. `UserController.update` NPEs when `ownNames` is `null`.
*Fix:* add handlers + bean validation on request records (G-ARCH-02); return RFC 9457 problem details with field errors; frontend shows them inline.

**G-OPS-04 — Not packaged to run** · P2 · M
*Evidence:* two terminals (`gradle bootRun`, `npm run dev`); JDK 21 and Tesseract must be pre-installed (error text and README hint are macOS-only); port 8080 fixed.
*Fix:* Boot serves the built frontend (Gradle task copies `frontend/dist`); `jpackage` installer or Docker Compose; first-run check for Tesseract with install guidance; optional launchd agent; configurable/auto-picked port.

### 3.7 Testing

Backend: 126 tests; ~2.1k test LOC against ~7.3k main LOC. Parsers, bill rules, matchers, schema triggers and redemption pairing are well covered. Frontend: **0** tests. CI: **none**.

**G-TEST-01 — The pipeline users depend on is untested end to end** · P1 · M
*Evidence:* roughly 20 production classes are never referenced by any test, including `ImportService` (upload → preview → edit → commit), `TransactionController` (edit / flag / link / bulk), `InvestmentLinker`, `PpfService`, `PpfReconciler`, `CardController`, `AccountController`, `UserController`, `BackupController`, `ApiExceptionHandler`, `FormatDetector`. `InvestmentController` / `ReportController` / `PeriodReportController` are exercised only through the redemption scenario (`RedemptionPairingTest`, 7 tests).
*Fix:* golden integration tests per bank using synthetic statements: import → commit → re-import (no-op) → report totals asserted.

**G-TEST-02 — The multi-user boundary is tested in one class** · P1 · M
*Evidence:* ownership is enforced by hand in ~50 queries (correctly, today); only `BillMatcherTest` exercises two users.
*Fix:* a generated test that walks every mapped route and calls it as user B against user A's ids, expecting 404; long term make scoping structural (G-PERF-01 `user_id` column + repository-level filter).

**G-TEST-03 — No property/invariant tests on money** · P2 · M
*Fix:* (jqwik) random ledgers → invariants: every txn counted once; Σ buckets reconciles with Σ signed amounts excluding paired transfers; import idempotence; overlapping-window imports; **import-order independence** (see G-DATA-11).

**G-TEST-04 — Controllers are constructed by hand; no HTTP-level tests** · P3 · S
*Evidence:* `new InvestmentController(jdbc, user)` style. Serialisation, validation, header handling and error mapping are never exercised.
*Fix:* `@WebMvcTest` / `MockMvc` slices for the critical routes.

**G-TEST-05 — Fixtures and OCR accuracy** · P2 · S
*Evidence:* `*.pdf`, `*.xls*`, `*.csv` are gitignored, so real statements cannot be fixtures, and OCR (ICICI) is only tested at the text-parsing step.
*Fix:* a script that generates synthetic statements for each bank; a documented "how to add a bank test"; skip markers for tests needing Tesseract in CI.

**G-TEST-06 — Frontend has no tests** · P2 · M
*Fix:* Vitest + Testing Library for `inr()` and the Transactions editor; one Playwright smoke test (import → commit → see in Reports).

### 3.8 Product: gaps against the goal "no overhead, answers readily available"

Today's manual-work inventory, in the order it hurts: (1) fetch each bank statement and type each file password; (2) review each preview and commit; (3) work the *Needs review* queue and hand-link self-transfers, card payments, redemptions; (4) enter every investment value by hand; (5) define bills by hand; (6) navigate eight tabs to learn how you're doing.

**G-PROD-01 — No zero-touch ingestion** · P1 · L → *F1*
**G-PROD-02 — No "where do I stand?" home** · P1 · M → *F2*
*Evidence:* the app opens on `/accounts`; Reports are retrospective tables; nothing shows net worth, month-to-date vs normal, upcoming bills, stale data, or the review-queue size.
**G-PROD-03 — Investments are cost-basis only** · P1 · L → *F3*
*Evidence:* invested / redeemed / returns / manual valuations. No prices or NAVs, no XIRR/CAGR, no allocation, no net worth; `investment_holdings_detail` only records company names for dividends. For "track investments without overhead" this is the largest functional hole.
**G-PROD-04 — Rules and categories can't be managed** · P2 · M → *F4*
*Evidence:* the only rule UI is "apply to all from this counterparty"; no list/edit/delete, no way to add categories, no "why was this classified like this" (the preview shows a `suggestedBy`, the stored row doesn't), seeded personal rules can't be disabled.
**G-PROD-05 — No budgets, goals or alerts** · P2 · M → *F5*
**G-PROD-06 — No export, no portability** · P2 · S → *F6*
**G-PROD-07 — No tax / year-end view** · P2 · M → *F7*
**G-PROD-08 — Desktop-only; cash entry needs a laptop** · P3 · M → *F8*
**G-PROD-09 — Narrow institution coverage** · P2 · M → *F9*
*Evidence:* HDFC/SBI savings, HDFC/Scapia/ICICI cards, SBI PPF. README "not implemented": SBI PDF, relationship summary. No other banks, UPI-app exports, wallets, brokers, MFs, NPS, EPF.
**G-PROD-10 — No onboarding** · P3 · S
*Evidence:* a new user starts on an empty page; "+ User" uses `window.prompt`; the README is the onboarding. Add a first-run wizard (own names, add accounts, import first file, optional demo data).
**G-PROD-11 — Trust signals are scattered** · P2 · M → *F10*
*Evidence:* reconciliation checks exist (`/sanity`, validator) but there is no single place that says "your data is complete and consistent through <date>; here is what isn't".

### 3.9 Frontend

**G-FE-01 — Untyped data layer, hand-rolled fetching** · P1 · M
*Evidence:* 200 `any`; `useApi` has no cancellation or cache, so a slow earlier response can overwrite a newer one when `path` changes quickly (verified: no abort/sequence guard).
*Fix:* generated types (G-ARCH-02) + TanStack Query (the README already lists it as intended).

**G-FE-02 — No lint, format or tests** · P2 · S — see G-REPO-05, G-TEST-06.

**G-FE-03 — UX / accessibility** · P2 · M
*Evidence:* clickable `<tr onClick>` with no keyboard or ARIA; debit/credit distinguished mainly by colour; user switch is a full page reload; errors are a single red box; no loading or empty states; wide tables are unusable on a phone; no dark mode.

**G-FE-04 — Information is only tables** · P3 · M
*Evidence:* the only visuals are CSS bars in Reports. Add trend lines (spend, net worth), category breakdown, a coverage calendar.

---

## 4. Feature proposals

Each is designed to reuse the existing engine and to land on the target architecture (section 5) so it *reduces* future cost.

### F1 — Zero-touch ingestion ("drop it and forget it") · closes G-PROD-01
- **Sources:** a watched folder (`~/Statements/`, `WatchService`), plus optional IMAP polling of a dedicated mailbox label for bank-statement attachments.
- **Passwords:** stored once per bank/account pattern in the OS keychain (never in the DB); the importer tries them automatically.
- **Pipeline:** detect → parse → validate → classify → **auto-commit iff every validator check passes and the account resolves unambiguously.** Decouple *commit* from *review*: rows that need a look go to an asynchronous **Review Queue** instead of blocking the commit.
- **Failure path:** the file moves to `_failed/` with a reason; nothing is half-imported.
- **Notify:** one digest — "3 statements imported, 7 items need you".
- **Prerequisites:** G-ARCH-07 (services callable without a request), G-ARCH-04 (importer SPI), G-DATA-03 (pure preview), **G-DATA-01 (rollback as the safety net for auto-commit)**.
- **Acceptance:** drop a file → it appears in Imported within ~30 s with no clicks; a statement with a failing check never commits; rollback restores the prior state exactly.
- **Research spike (not a commitment):** India's Account Aggregator framework could remove downloads entirely, but participation requires regulated roles; evaluate feasibility for a personal tool before planning around it.

### F2 — "Where do I stand?" home · closes G-PROD-02, G-FE-04
Net worth (accounts + valuations − card dues), month-to-date spend vs trailing 3-month median, savings rate, bills due in the next 14 days, **data freshness per account** (amber when the last statement is >35 days old), review-queue count, and the top 3 anomalies. Reads from the effect view (G-ARCH-03) plus a `net_worth_snapshot` table.

### F3 — Investments v2: prices, lots, XIRR, net worth · closes G-PROD-03
- **Model:** `instrument(isin, kind, name, amfi_code, symbol)`, `lot(buy/sell)`, `price(instrument, date, value)`, alongside today's account-level `investments` (keep it as the cash-flow truth and keep redemption pairing).
- **Prices:** mutual-fund NAVs from AMFI's public daily file; equities from an end-of-day source (check its terms); a daily refresh job. Manual valuations remain as an override.
- **Imports:** CAMS/KFintech consolidated statement (MFs), broker tradebook/holdings (e.g. Zerodha), NPS and EPF statements through the importer SPI.
- **Metrics:** XIRR per holding and portfolio, absolute return, allocation by asset class, FD maturity ladder with reminders.
- **Acceptance:** after importing one CAS, the Investments page shows current value and XIRR with no further typing, and refreshes daily.
- *Note:* this adds outbound network calls to a local-only app — make it explicit, opt-in and documented.

### F4 — Rules and categorisation 2.0 · closes G-PROD-04
Rule CRUD with a **dry-run against history** ("matches 41 rows, 3 would change"); store and show *why* each row was classified (rule id / bill / your earlier edits); bulk review grouped by counterparty ("accept all 12 SWIGGY rows"); merchant-name normalisation table; per-user rule packs (G-ARCH-05); optional, opt-in **on-device** model suggestions for the long tail, kept strictly behind the existing "learn only from human edits" principle.

### F5 — Budgets and alerts · closes G-PROD-05
Monthly category budgets with progress on the home page; alerts for >2σ category spend, a new recurring charge, a changed bill amount, a missed bill (the bills engine already detects missed/overdue). Delivery: home page first, optional push/email later.

### F6 — Data portability and API · closes G-PROD-06
CSV/XLSX export of any filtered view; full JSON export; generic CSV import with a column-mapping wizard; OpenAPI docs; optional read-only token for scripts or a spreadsheet.

### F7 — Tax and financial-year pack · closes G-PROD-07
Per-FY interest income by source, dividends, 80C ledger (PPF deposits, ELSS purchases, insurance premiums), advance-tax tracker, capital gains from lots (needs F3); one-click export for a CA. Builds on the existing FY selector in Reports.

### F8 — Mobile quick-add · closes G-PROD-08
Installable PWA, three-tap cash entry, paste-an-SMS/receipt parser. Requires G-SEC-01/02 first, since it implies LAN access.

### F9 — Institution SDK and packs · closes G-PROD-09
The `StatementImporter` SPI (G-ARCH-04) with `docs/adding-a-bank.md` and a golden-file harness. Priority order by likely user value: SBI PDF/relationship summary → other major savings banks → UPI-app/wallet exports → broker/CAS (F3).

### F10 — Data Health Center · closes G-PROD-11
One page listing integrity issues with a one-click fix each: months whose running balance doesn't reconcile (logic exists in `/sanity`), **gaps between statements** (a per-account coverage calendar), suspected duplicates, unpaired transfers, unlinked investment rows, stale accounts. This is the feature that lets a user *trust* automation enough to stop checking.

---

## 5. Target architecture and principles

```
platform/        config, Clock, errors (problem+json), security/session, DB (read/write pools), logging
ledger/          Money, Transaction, TxnType (enum), the effect view and its tests        ← one definition of "what counts"
ingestion/       StatementImporter SPI, pipeline (detect→parse→validate→classify), watcher, preview/commit/rollback
classification/  rule engine (typed conditions), history learner, bill hints, explanations
reconciliation/  transfers, card payments, PPF, redemptions — each a `Reconciler.run(scope)`; incremental, order-independent
investments/     holdings, lots, prices, XIRR, net worth
bills/           (existing) 
reporting/       read-only queries over the effect view → DTOs
web/             thin controllers, request/response records, OpenAPI
```

**Dependency rule:** `web → app → domain ← persistence`. Enforce with ArchUnit tests: no controller touches `JdbcClient`; no `Map<String,Object>` in a public signature; `reporting` only reads views; every repository method takes a `UserId`.

| Principle | Where it applies here |
|---|---|
| Single responsibility | Controllers adapt HTTP; services hold use-cases; repositories hold SQL (G-ARCH-01) |
| Open/closed | New bank = new `StatementImporter`; new merchant knowledge = a rule pack, not a Java edit (G-ARCH-04/05) |
| Dependency inversion | Importers, price sources and notifiers are ports with adapters; `Clock` injected (G-DATA-06) |
| DRY — for *rules*, not text | The money-effect view is the single source of truth (G-ARCH-03) |
| Immutable facts, mutable interpretation | Keep the existing trigger design; add rollback and audit around it |
| Idempotency and order-independence | Every importer/reconciler is a no-op on re-run, in any order (G-DATA-11) |
| Make illegal states unrepresentable | `TxnType` enum, typed rule conditions, `UserId` value type |
| Fail loudly | No swallowed exceptions (`RuleEngine.matches`), no 500s for bad input (G-OPS-03) |

---

## 6. Roadmap

Rule for every phase: **characterise before you change** — add the golden/invariant test first, then refactor under it, in small PRs that stay green.

| Phase | Theme | Contents | Exit criteria |
|---|---|---|---|
| **0 — this week** | Stop the bleeding | G-REPO-01…05 (audit, commit, wrapper, CI skeleton, gitleaks); G-SEC-02 (mandatory header, `Host`/`Origin` check); G-OPS-01a (auto-backup before migrate); G-PERF-01 (indexes migration V21) | Repo has history and passes CI on a clean clone; personal data is out of tracked files |
| **1 — 1–2 wks** | Safety net | G-OPS-03 (error handlers), G-DATA-06 (Clock), G-DATA-01 (import rollback), G-OPS-01b (scheduled backups + restore), G-TEST-01/02 (golden import tests, isolation test), G-PERF-05 | An import can be undone; a restore is tested in CI; cross-user access is covered by a generated test |
| **2 — 2–4 wks** | Structure | G-ARCH-02 (DTOs + OpenAPI + TS types, endpoint by endpoint), G-ARCH-03 (effect view + invariants), G-ARCH-01 (extract services: transactions → reporting → investments → bills), G-ARCH-04 (importer SPI), G-DATA-07/08 (overrides table, typed rules), G-ARCH-07, G-PERF-02/03 | No controller touches `JdbcClient`; all three report surfaces read one view; adding a bank touches one package |
| **3 — 3–5 wks** | Zero-touch + trust | F1 (watcher, keychain, auto-commit policy, review queue), F10 (data health), F2 (home), G-SEC-01 (sessions), G-OPS-04 (packaging), onboarding (G-PROD-10) | A new user installs one artifact, drops statements in a folder, and sees an accurate home page without a single click |
| **4 — 4–8 wks** | Investments that run themselves | F3 (instruments, lots, prices, XIRR, CAS import), net worth, FD ladder | MF portfolio value and XIRR are correct after one CAS import, then refresh daily |
| **5 — ongoing** | Reach | F4 (rules UI), F5 (budgets/alerts), F6 (export/API), F7 (tax pack), F8 (PWA), F9 (more banks) | Prioritise by what the target user actually asks for |

### Quick wins (each ≤ half a day)
1. Add `.DS_Store`, `*.tsbuildinfo`, `.idea/`, `backups/` to `.gitignore`; run gitleaks. 
2. `gradle wrapper`; commit it.
3. Make `X-User-Id` mandatory for `/api/**`.
4. Add handlers for `DateTimeException`, `ArithmeticException`, `NullPointerException`-on-input, malformed bodies → 400.
5. Clamp `limit` to `[1, 500]`; null-check `ownNames` in `UserController.update`.
6. Migration `V21__indexes.sql` (section G-PERF-01).
7. Copy the DB to `backups/pre-migrate-<version>.db` before Flyway runs.
8. Move the `matcher.run` out of `GET /api/bills` (explicit `POST /api/bills/match` already exists).
9. Replace `LocalDate.now()` with an injected `Clock` in the six call sites.
10. Split the README (quickstart vs reference); mark `plan.md` historical.
11. ESLint + Prettier + `tsc --noEmit` in CI.
12. Remove `add_missing_sbi_txn.sql` once G-DATA-02 exists.

---

## 7. Guardrails — a Definition of Done that keeps it maintainable

- **New endpoint:** request/response records with `@Valid`; OpenAPI regenerated and TS types updated; ownership enforced in the repository, not ad hoc; a test that user B gets 404 on user A's id.
- **New money rule:** change the effect view only; add an invariant test; never add a second SQL expression of the same rule.
- **New institution:** implements the importer SPI; ships golden fixtures; passes parse → validate → commit → re-import (no-op) → rollback.
- **No `LocalDate.now()` / `Instant.now()`** in business code; no `Map<String,Object>` across a module boundary; no swallowed exceptions.
- **Migrations:** forward-only, schema-only; data repairs are named, dry-runnable maintenance tasks; every release is tested against an anonymised snapshot of a real database.
- **Decisions:** one short ADR per non-obvious choice (why a single SQLite writer, why these transaction types, why learn only from human edits).
- **Product health metrics:** % of statements auto-committed; % of rows classified without review; median time from "file dropped" to "visible"; weekly self-reported minutes of manual work (target: trending toward zero).

---

## 8. Open questions for the owner

1. **Is the GitHub repository public?** This decides how urgent G-REPO-02 is.
2. **Who is the target user** — family members sharing one Mac, or independent people each installing their own copy? It drives G-SEC-01 (per-user lock) versus G-OPS-04 (packaging) priority.
3. **Is outbound network acceptable** for prices (F3), mail polling (F1) and dependency checks, given the "local only" promise? If yes, which of those would you want opt-in?
4. **Appetite for an on-device model** in classification (F4), or rules-only?
5. **Which institutions** matter most after HDFC/SBI/ICICI/Scapia?
6. **Multi-currency** — is it ever needed, or should INR be an explicit, documented constraint?
