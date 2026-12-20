package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportRollbackService;
import com.mihir.expenses.importers.ImportService;
import com.mihir.expenses.importers.StatementStore;
import com.mihir.expenses.importers.ImportViews.*;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/imports")
public class ImportController {
    private final ImportService svc;
    private final ImportRollbackService rollbacks;
    private final CurrentUser user;
    private final StatementStore store;
    public ImportController(ImportService svc, ImportRollbackService rollbacks, CurrentUser user, StatementStore store) { this.svc = svc; this.rollbacks = rollbacks; this.user = user; this.store = store; }

    /** Dry run: what re-parsing the retained original file would change (G-DATA-05). Nothing is written. */
    @PostMapping("/{id}/reparse")
    public ImportService.ReparseDiff reparse(@PathVariable long id, @RequestParam(value = "password", required = false) String password) { return svc.reparse(user.id(), id, password, store); }

    @PostMapping(consumes = "multipart/form-data")
    public ImportPreview upload(@RequestParam("file") MultipartFile file,
                                      @RequestParam(value = "password", required = false) String password,
                                      @RequestParam(value = "accountId", required = false) Long accountId) throws Exception {
        return svc.upload(user.id(), file.getOriginalFilename() == null ? "statement" : file.getOriginalFilename(), file.getBytes(), password, accountId);
    }

    @GetMapping public List<ImportHistoryRow> list() { return svc.list(user.id()); }
    @GetMapping("/{id}") public BankImportPreview get(@PathVariable long id) { return svc.detail(user.id(), id); }

    @PatchMapping("/{id}/rows/{index}")
    public ImportRow editRow(@PathVariable long id, @PathVariable int index, @RequestBody Map<String, Object> body) {
        return svc.editRow(user.id(), id, index, body);
    }

    @PostMapping("/{id}/commit") public ImportPreview commit(@PathVariable long id) { return svc.commit(user.id(), id); }

    /** What undoing this import would remove (for the confirmation dialog). */
    @GetMapping("/{id}/rollback-impact") public RollbackImpact rollbackImpact(@PathVariable long id) { return rollbacks.impact(id); }

    /** Undo a committed import: remove its rows and links, so the file can be imported again. */
    @PostMapping("/{id}/rollback") public RollbackResult rollback(@PathVariable long id) { return rollbacks.rollback(id); }
}
