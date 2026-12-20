package com.mihir.expenses.importers;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import org.springframework.lang.Nullable;

/**
 * The shapes the import endpoints return. The preview rows and checks are stored as JSON on the import (preview_json, error_details,
 * card_meta_json); these records are what that JSON is read into for the response. Field names are the JSON names.
 */
public final class ImportViews {
    private ImportViews() {}

    /**
     * One row of a bank or card statement preview. A card row also carries {@code time} and {@code cardholder}. {@code description} and
     * {@code overridden} appear once a row has been edited by hand; {@code overridden} lists the fields the user changed.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ImportRow(String txnDate, @Nullable String time, @Nullable String valueDate, long amountPaise, String direction, @Nullable Long balanceAfterPaise,
                            @Nullable String rawDescription, @Nullable String bankRef, @Nullable String channel, @Nullable String upiRrn,
                            @Nullable String counterpartyName, @Nullable String counterpartyVpa, @Nullable String counterpartyBankIfsc, @Nullable String upiNote,
                            @Nullable String cardholder, boolean recurring, @Nullable String dedupeKey, boolean duplicate, boolean narrationDiffers,
                            @Nullable String existingNarration, String txnType, @Nullable Long categoryId, @Nullable Long investmentId, boolean needsReview,
                            @Nullable String suggestedBy, @Nullable String description, @Nullable List<String> overridden) {}

    /** The statement summary of a credit-card import. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ImportCardMeta(String cardMasked, @Nullable String last4, String statementDate, @Nullable String dueDate, long openingPaise, long creditsPaise,
                                 long purchasesPaise, long financePaise, long totalDuePaise, long calcDuePaise, @Nullable Long minDuePaise,
                                 @Nullable Long creditLimitPaise) {}

    /** What an upload, a commit or a lookup of one import returns: a bank or card statement, or a PPF statement. {@code kind} says which. */
    @Schema(oneOf = {BankImportPreview.class, PpfImportPreview.class})
    public sealed interface ImportPreview permits BankImportPreview, PpfImportPreview {}

    /** A bank or card statement import. cardMeta is set for a card statement. alreadyImported is true only on an upload of a file seen before. */
    public record BankImportPreview(String kind, long id, long accountId, String account, String bank, String fileName, @Nullable String fileFormat,
                                    @Nullable String periodFrom, @Nullable String periodTo, @Nullable Long openingPaise, @Nullable Long closingPaise,
                                    @Nullable Integer rowsParsed, @Nullable Integer rowsInserted, @Nullable Integer rowsDuplicate, @Nullable Integer rowsFlagged,
                                    String status, List<ImportRow> rows, List<StatementValidator.Check> checks, @Nullable ImportCardMeta cardMeta,
                                    @Nullable Boolean alreadyImported) implements ImportPreview {
        public BankImportPreview withAlreadyImported(boolean v) {
            return new BankImportPreview(kind, id, accountId, account, bank, fileName, fileFormat, periodFrom, periodTo, openingPaise, closingPaise, rowsParsed,
                    rowsInserted, rowsDuplicate, rowsFlagged, status, rows, checks, cardMeta, v);
        }
    }

    /** One row of a PPF statement preview. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PpfPreviewRow(String date, String kind, String direction, long amountPaise, long balanceAfterPaise, @Nullable String rawDescription,
                                @Nullable String bankRef, @Nullable String sourceChannel, @Nullable String sourceRef, @Nullable String sourceBank,
                                @Nullable String sourceAccountLast4, boolean duplicate) {}

    /** A holding a PPF statement can be put into. */
    public record PpfHoldingOption(long id, String name, String kind) {}

    /** A PPF statement import. investmentId is the holding it goes into (null: a new one is created at commit). */
    public record PpfImportPreview(String kind, long id, String bank, String fileName, @Nullable String accountLast4, @Nullable String statementDate,
                                   @Nullable String periodFrom, @Nullable String periodTo, @Nullable String openDate, @Nullable Long interestRateBps,
                                   @Nullable Long closingPaise, @Nullable Integer rowsParsed, @Nullable Integer rowsInserted, @Nullable Integer rowsDuplicate,
                                   String status, @Nullable Long investmentId, String holding, List<PpfHoldingOption> holdingOptions, List<PpfPreviewRow> rows,
                                   List<StatementValidator.Check> checks, @Nullable Boolean alreadyImported) implements ImportPreview {
        public PpfImportPreview withAlreadyImported(boolean v) {
            return new PpfImportPreview(kind, id, bank, fileName, accountLast4, statementDate, periodFrom, periodTo, openDate, interestRateBps, closingPaise,
                    rowsParsed, rowsInserted, rowsDuplicate, status, investmentId, holding, holdingOptions, rows, checks, v);
        }
    }

    /** One line of the import history (bank, card and PPF imports together). */
    public record ImportHistoryRow(String kind, long id, String bank, String fileName, @Nullable String fileFormat, @Nullable String periodFrom,
                                   @Nullable String periodTo, @Nullable Integer rowsParsed, @Nullable Integer rowsInserted, @Nullable Integer rowsDuplicate,
                                   @Nullable Integer rowsFlagged, String status, @Nullable String createdAt, @Nullable String committedAt, String account) {}

    /** What undoing an import would remove. */
    public record RollbackImpact(long importId, String fileName, long rows, long editedRows, long billLinks, boolean canRollback) {}

    /** What an undone import removed. */
    public record RollbackResult(long importId, long rowsRemoved, long editedRowsRemoved, long transfersUnlinked) {}
}
