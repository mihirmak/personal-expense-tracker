package com.mihir.expenses.importers;

public final class FormatDetector {
    private FormatDetector() {}

    public enum Format { XLSX, XLS_OR_ENCRYPTED, PDF, UNKNOWN }

    /** Detect by content, not by file extension. */
    public static Format detect(byte[] b) {
        if (b.length >= 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F') return Format.PDF;
        if (b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4) return Format.XLSX;
        if (b.length >= 8 && (b[0] & 0xFF) == 0xD0 && (b[1] & 0xFF) == 0xCF && (b[2] & 0xFF) == 0x11 && (b[3] & 0xFF) == 0xE0)
            return Format.XLS_OR_ENCRYPTED;
        return Format.UNKNOWN;
    }
}
