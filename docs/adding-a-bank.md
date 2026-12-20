# Adding a bank

1. Write a parser class implementing `BankParser` (spreadsheets) or `PdfBankParser` (PDF) in `importers/`, annotate it `@Component` and `@Order`. `ImportService` discovers it; no other file changes.
2. Never use a real statement as a fixture (`*.pdf *.xls* *.csv` are git-ignored). Generate one: extend `backend/src/test/java/com/mihir/expenses/e2e/SyntheticStatements.java` with a method laid out like the bank's export (valid running balance, summary block).
3. Add a test beside `aGeneratedStatementImportsOnceAndRollsBackCleanly` in `ImportEndToEndTest`: upload, every validator check passes, commit inserts every row, uploading the same file again adds nothing, rollback removes everything.
4. To try it by hand, run `SyntheticStatements.main` with an output path and upload the file in the app.
5. Tests that need Tesseract (OCR) must be skipped when it is missing, so CI stays green.
