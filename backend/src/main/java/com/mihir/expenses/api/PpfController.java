package com.mihir.expenses.api;

import com.mihir.expenses.importers.ImportViews.PpfImportPreview;
import com.mihir.expenses.ppf.PpfService;
import com.mihir.expenses.ppf.PpfViews.*;
import org.springframework.web.bind.annotation.*;

/** PPF statement imports (uploaded through POST /api/imports) and the PPF view of a holding. */
@RestController
@RequestMapping("/api")
public class PpfController {
    private final PpfService svc;
    private final CurrentUser user;
    public PpfController(PpfService svc, CurrentUser user) { this.svc = svc; this.user = user; }

    @GetMapping("/ppf-imports/{id}") public PpfImportPreview get(@PathVariable long id) { return svc.detail(user.id(), id); }
    /** Before commit: {"investmentId": n} puts the statement into that holding, null creates a new one. */
    public record PpfHoldingRequest(Object investmentId) {}

    @PatchMapping("/ppf-imports/{id}")
    public PpfImportPreview setHolding(@PathVariable long id, @RequestBody PpfHoldingRequest b) {
        Object h = b.investmentId();
        return svc.setHolding(user.id(), id, h == null || String.valueOf(h).isBlank() ? null : Long.valueOf(String.valueOf(h)));
    }

    @PostMapping("/ppf-imports/{id}/commit") public PpfImportPreview commit(@PathVariable long id) { return svc.commit(user.id(), id); }

    /** Ledger, financial-year summary, interest checks and reconciliation for one PPF holding. */
    @GetMapping("/investments/{id}/ppf") public PpfView view(@PathVariable long id) { return svc.view(user.id(), id); }

    public record PpfLinkRequest(Object txnId) {}

    @PutMapping("/ppf-entries/{id}/match")
    public PpfOk link(@PathVariable long id, @RequestBody PpfLinkRequest b) {
        Object t = b.txnId();
        if (t == null || String.valueOf(t).isBlank()) throw new IllegalArgumentException("txnId is required");
        return svc.link(user.id(), id, Long.parseLong(String.valueOf(t).replace("#", "").trim()));
    }

    @DeleteMapping("/ppf-entries/{id}/match") public PpfOk unlink(@PathVariable long id) { return svc.unlink(user.id(), id); }
    @PostMapping("/ppf-entries/{id}/auto-match") public PpfOk auto(@PathVariable long id) { return svc.auto(user.id(), id); }
}
