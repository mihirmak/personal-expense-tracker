package com.mihir.expenses.api;

import com.mihir.expenses.bills.BillService;
import com.mihir.expenses.bills.BillViews.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Thin adapter over {@link BillService}: HTTP in, one call, JSON out. */
@RestController
@RequestMapping("/api")
public class BillController {
    private final BillService bills;
    private final CurrentUser user;

    public BillController(BillService bills, CurrentUser user) { this.bills = bills; this.user = user; }

    @GetMapping("/bills")
    public BillsOverview list() {
        return bills.list(user.id());
    }

    @GetMapping("/bills/{id}")
    public BillDetail get(@PathVariable long id) {
        return bills.get(user.id(), id);
    }

    @PostMapping("/bills")
    public BillDetail create(@RequestBody Map<String, Object> b) {
        return bills.create(user.id(), b);
    }

    @PatchMapping("/bills/{id}")
    public BillDetail update(@PathVariable long id, @RequestBody Map<String, Object> b) {
        return bills.update(user.id(), id, b);
    }

    @DeleteMapping("/bills/{id}")
    public BillDeleted delete(@PathVariable long id) {
        return bills.delete(user.id(), id);
    }

    @PostMapping("/bill-receivers")
    public BillReceiverView createReceiverApi(@RequestBody Map<String, Object> b) {
        return bills.createReceiverApi(user.id(), b);
    }

    @PatchMapping("/bill-receivers/{id}")
    public BillReceiverView updateReceiver(@PathVariable long id, @RequestBody Map<String, Object> b) {
        return bills.updateReceiver(user.id(), id, b);
    }

    @DeleteMapping("/bill-receivers/{id}")
    public BillDeleted deleteReceiver(@PathVariable long id) {
        return bills.deleteReceiver(user.id(), id);
    }

    @PostMapping("/bill-receivers/{id}/hints")
    public BillReceiverView addHint(@PathVariable long id, @RequestBody Map<String, Object> b) {
        return bills.addHint(user.id(), id, b);
    }

    @DeleteMapping("/bill-hints/{id}")
    public BillDeleted deleteHint(@PathVariable long id) {
        return bills.deleteHint(user.id(), id);
    }

    @GetMapping("/bill-receivers/counterparties")
    public List<BillPayee> counterparties(@RequestParam(defaultValue = "") String q) {
        return bills.counterparties(user.id(), q);
    }

    @PutMapping("/bills/{id}/payments/{txnId}")
    public BillDetail link(@PathVariable long id, @PathVariable long txnId, @RequestBody(required = false) Map<String, Object> body) {
        return bills.link(user.id(), id, txnId, body);
    }

    @DeleteMapping("/bills/{id}/payments/{txnId}")
    public BillDetail unlink(@PathVariable long id, @PathVariable long txnId) {
        return bills.unlink(user.id(), id, txnId);
    }

    @PostMapping("/bill-txns/{txnId}/automatic")
    public BillTxn automatic(@PathVariable long txnId) {
        return bills.automatic(user.id(), txnId);
    }

    @PostMapping("/bill-txns/{txnId}/ignore")
    public BillTxn ignore(@PathVariable long txnId) {
        return bills.ignore(user.id(), txnId);
    }

    @PostMapping("/bills/match")
    public BillMatchResult matchNow() {
        return bills.matchNow(user.id());
    }

    @GetMapping("/bills/review")
    public List<BillReviewItem> review() {
        return bills.review(user.id());
    }

    @GetMapping("/bills/discover")
    public List<BillDiscovery> discover() {
        return bills.discover(user.id());
    }

}
