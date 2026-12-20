package com.mihir.expenses.importers;

import org.apache.poi.openxml4j.util.ZipSecureFile;

/**
 * Ceilings for files we did not write. A real statement is a handful of PDF pages or a few thousand rows; anything far
 * beyond that is refused with a clear message instead of exhausting memory (zip bombs, enormous PDFs, runaway sheets).
 * The request size itself is capped by {@code spring.servlet.multipart.max-file-size}.
 */
public final class UploadLimits {
    public static final int MAX_PDF_PAGES = 200;
    public static final int MAX_ROWS = 50_000;
    static final long MAX_ZIP_ENTRY_BYTES = 200L * 1024 * 1024;
    static final long MAX_ZIP_TEXT_BYTES = 100L * 1024 * 1024;
    static final double MIN_INFLATE_RATIO = 0.01;   // POI's own default, stated here so it cannot be relaxed unnoticed

    private UploadLimits() {}

    /** Applies the zip-bomb limits of POI (process-wide settings); safe to call repeatedly. */
    public static void applyPoiLimits() {
        ZipSecureFile.setMinInflateRatio(MIN_INFLATE_RATIO);
        ZipSecureFile.setMaxEntrySize(MAX_ZIP_ENTRY_BYTES);
        ZipSecureFile.setMaxTextSize(MAX_ZIP_TEXT_BYTES);
    }

    public static void requireWithinRowLimit(long rows) {
        if (rows > MAX_ROWS)
            throw new ImportException(422, "This file has " + rows + " rows; at most " + MAX_ROWS + " are accepted. Split it by period and import the parts.");
    }
}
