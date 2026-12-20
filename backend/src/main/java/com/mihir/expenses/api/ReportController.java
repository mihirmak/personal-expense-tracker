package com.mihir.expenses.api;

import com.mihir.expenses.reports.ReportService;
import com.mihir.expenses.reports.ReportService.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Thin adapter over {@link ReportService}: HTTP in, one call, JSON out. */
@RestController
@RequestMapping("/api")
public class ReportController {
    private final ReportService service;
    private final CurrentUser user;

    public ReportController(ReportService service, CurrentUser user) { this.service = service; this.user = user; }

    @GetMapping("/money-flow")
    public List<MoneyFlowMonth> moneyFlow() {
        return service.moneyFlow(user.id());
    }

    @GetMapping("/money-flow/{month}/{kind}")
    public List<FlowTransaction> flowTransactions(@PathVariable String month, @PathVariable String kind) {
        return service.flowTransactions(user.id(), month, kind);
    }

    @GetMapping("/sanity")
    public List<SanityRow> sanity() {
        return service.sanity(user.id());
    }

}
