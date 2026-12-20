package com.mihir.expenses.api;

import com.mihir.expenses.ops.BackupService;
import com.mihir.expenses.ops.ExportService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class BackupController {
    private final BackupService backups;
    private final ExportService exports;
    private final CurrentUser user;

    public BackupController(BackupService backups, ExportService exports, CurrentUser user) {
        this.backups = backups;
        this.exports = exports;
        this.user = user;
    }

    /** Everything the current user owns as one JSON document (G-PROD-06). */
    @GetMapping("/export")
    public Map<String, Object> export() {
        return exports.export(user.id());
    }

    /** Consistent, integrity-checked copy of the live database (VACUUM INTO). */
    @PostMapping("/backup")
    public Map<String, String> backup() {
        return Map.of("path", backups.backup(BackupService.MANUAL).toString());
    }

    /** Backups on disk, newest first (kind: manual | daily | pre-migrate). */
    @GetMapping("/backups")
    public List<BackupService.BackupInfo> list() {
        return backups.list();
    }
}
