package com.mihir.expenses.api;

import com.mihir.expenses.reports.PeriodReportService;
import com.mihir.expenses.reports.PeriodReportService.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Thin adapter over {@link PeriodReportService}: HTTP in, one call, JSON out. */
@RestController
@RequestMapping("/api/period-report")
public class PeriodReportController {
    private final PeriodReportService service;
    private final CurrentUser user;

    public PeriodReportController(PeriodReportService service, CurrentUser user) { this.service = service; this.user = user; }

    @GetMapping("/bounds")
    public Bounds bounds() {
        return service.bounds(user.id());
    }

    @GetMapping
    public PeriodReport report(@RequestParam String from, @RequestParam String to) {
        return service.report(user.id(), from, to);
    }

    @GetMapping("/transactions")
    public List<DrillRow> transactions(@RequestParam String from, @RequestParam String to, @RequestParam String kind, @RequestParam(required = false) String categoryId, @RequestParam(required = false) String month) {
        return service.transactions(user.id(), from, to, kind, categoryId, month);
    }

}
