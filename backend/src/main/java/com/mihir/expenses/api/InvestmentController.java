package com.mihir.expenses.api;

import com.mihir.expenses.investments.InvestmentService;
import com.mihir.expenses.investments.InvestmentService.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Thin adapter over {@link InvestmentService}: HTTP in, one call, JSON out. */
@RestController
@RequestMapping("/api/investments")
public class InvestmentController {
    private final InvestmentService service;
    private final CurrentUser user;

    public InvestmentController(InvestmentService service, CurrentUser user) { this.service = service; this.user = user; }

    @GetMapping
    public List<Holding> list(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return service.list(user.id(), from, to);
    }

    @GetMapping("/{id}")
    public HoldingDetail get(@PathVariable long id, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return service.get(user.id(), id, from, to);
    }

    @GetMapping("/{id}/cell/{kind}")
    public List<CellRow> cell(@PathVariable long id, @PathVariable String kind, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return service.cell(user.id(), id, kind, from, to);
    }

    @PostMapping
    public HoldingDetail add(@RequestBody NewHolding b) {
        return service.add(user.id(), b);
    }

    @PutMapping("/{id}/terms")
    public HoldingDetail terms(@PathVariable long id, @RequestBody TermsRequest b) {
        return service.terms(user.id(), id, b);
    }

    @PostMapping("/{id}/valuations")
    public HoldingDetail addValuation(@PathVariable long id, @RequestBody ValuationRequest b) {
        return service.addValuation(user.id(), id, b);
    }

    @PostMapping("/{id}/contributions")
    public HoldingDetail contribute(@PathVariable long id, @RequestBody ContributionRequest b) {
        return service.contribute(user.id(), id, b);
    }

}
