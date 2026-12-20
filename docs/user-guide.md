# User guide

For someone who just wants their money in one place without babysitting it. Technical details are in the README; this page is the routine.

## The routine (about ten minutes a month)

1. **Download statements** from your bank or card issuer (Excel or PDF; see the README for the supported ones).
2. **Import → drop the files** (several at once is fine). Each file gets a preview with checks: the running balance, row counts and totals must agree with the statement itself.
   If a check fails, nothing can be committed, so a bad parse never reaches your data.
3. **Commit** each preview that shows all checks passing. Importing the same file twice, or two files that overlap, adds nothing twice.
4. **Look at the line under the top bar.** It tells you whether you can trust the screen: the newest transaction date, how old the last backup is, and how many rows wait for review.
5. **Clear the review list** if it is not empty: *Transactions → Needs review*. Correct a row once and rules remember it for next time.

That is all. Everything else (reports, bills, investments, cards) is computed from what you imported.

## Where to look for what

| You want to know | Go to |
|---|---|
| How much came in, went out, was invested this month / financial year | **Reports** (or **Money flow** for month by month) |
| Why a number is what it is | Click the number: every cell opens the transactions behind it |
| What is due and what is overdue | **Bills** |
| What a credit card owes and which payment settled which statement | **Cards** |
| What each investment put in, returned and is worth | **Investments** |
| Whether the books balance | **Money flow → Sanity panel** (opening + in − out = closing, per month and account) |
| A spreadsheet of the monthly figures | **Money flow → Export months as CSV** (the chosen financial year, or all time) |

## When something goes wrong

- **A bad import**: Import → history → open it → **Undo this import**. It shows exactly what will be removed, then removes it in one step. Fix the cause and import the file again.
- **A wrong category or type on a row**: open the row and change it. Imported amounts, dates and bank text are locked on purpose; only your interpretation can change.
- **Something looks off after an upgrade**: a verified backup is taken automatically before any database upgrade. See *Backups* below.
- **A payment counted twice or not at all**: use the row's own panel (*Link other side*, *Link to a card statement…*, *Count as PPF*). Hand-made links are never overwritten by automatic matching; *Automatic* hands the row back.

## Backups

A verified copy is made once a day and before any pending upgrade, in `~/.expense-tracker/backups/`. The **Backup** button makes one on demand.
To restore: stop the backend, run `scripts/restore-backup.sh`, pick a copy. It refuses a corrupt one and keeps the database it replaces.

## Keeping your data safe

- The database is a plain file. Turn on FileVault (macOS) so the disk is encrypted.
- To encrypt backups too, start the backend with `TRACKER_BACKUP_PASSPHRASE` set. Backups become `.db.enc`; `scripts/restore-backup.sh` opens them when the variable is set, and so does `openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -md sha256 -pass env:TRACKER_BACKUP_PASSPHRASE -in X.db.enc -out X.db`. Lose the passphrase and those backups are gone.
- To keep a copy of every uploaded statement, set `tracker.retain-statements=true`. They are stored unencrypted under `~/.expense-tracker/statements/`. After a parser fix, `POST /api/imports/<id>/reparse` shows what the new parser would change for a committed import, without changing anything.

## Your own categories and institutions

- Add, rename and delete your own categories with `POST/PATCH/DELETE /api/categories`; shared ones cannot be changed.
- To teach the app other fixed-deposit banks or brokers, copy `backend/src/main/resources/institutions/default.json`, edit it, and start with `TRACKER_INSTITUTIONS_FILE` pointing at it.

## If your database predates the public repository

Migrations V5, V6 and V18 were edited to remove personal data, so a database created earlier fails start-up with "checksum mismatch". Start once with `TRACKER_FLYWAY_REPAIR=true`: a verified backup is taken, the checksums are re-recorded, and your data is untouched. Remove the variable afterwards.

## Taking your data with you

`GET /api/export` (send the `X-User-Id` header) returns everything you own — accounts, transactions, investments, valuations, bills, rules — as one JSON document. Money is integer paise.
Keep a copy somewhere else too (another disk or cloud folder): the backups folder is on the same disk as the database.

## More than one person

Pick the user in the top bar. Each user has their own accounts, cash, holdings, bills, imports and rules; nothing is shared except the category list.
Add a user with **+ User** (name, and the name prefix their bank prints for them, used to recognise transfers between their own accounts).
There are no passwords: the app only answers on your own computer (see ADR 4), so anyone who can use this computer can switch users.

## Limits

Files up to 20 MB, PDFs up to 200 pages and 50,000 rows are accepted. If your statement is larger, split it by period.
- `scripts/check.sh`: runs the backend tests and prints only compile errors or failing tests with their messages (so a failure can be pasted in one go).
