package com.mihir.expenses.importers;

public class ImportException extends RuntimeException {
    private final int status;
    public ImportException(int status, String message) { super(message); this.status = status; }
    public int status() { return status; }
}
