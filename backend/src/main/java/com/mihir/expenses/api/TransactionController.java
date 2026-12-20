package com.mihir.expenses.api;

import com.mihir.expenses.transactions.TransactionCommands;
import com.mihir.expenses.transactions.TransactionCommands.*;
import com.mihir.expenses.transactions.TransactionQueries;
import com.mihir.expenses.transactions.TransactionQueries.TransactionDetail;
import com.mihir.expenses.transactions.TransactionQueries.TransactionView;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Thin adapter: HTTP in, one call to {@link TransactionQueries} / {@link TransactionCommands}, typed JSON out. */
@RestController
@RequestMapping("/api")
public class TransactionController {
    private final TransactionQueries queries;
    private final TransactionCommands commands;
    private final CurrentUser user;

    public TransactionController(TransactionQueries queries, TransactionCommands commands, CurrentUser user) {
        this.queries = queries; this.commands = commands; this.user = user;
    }

    // ---- reads

    @GetMapping("/transactions")
    public TransactionQueries.Page list(@RequestParam Map<String, String> q) { return queries.list(user.id(), q); }

    /** Current database state of several transactions at once (used by the "Link by ID" preview). Unknown / deleted IDs are simply absent. */
    @GetMapping("/transactions/by-ids")
    public List<TransactionView> byIds(@RequestParam String ids) { return queries.byIds(user.id(), ids); }

    @GetMapping("/transactions/{id}")
    public TransactionDetail get(@PathVariable long id) { return queries.get(user.id(), id); }

    // ---- writes

    /** Manual cash entry; idempotent through clientRequestId. */
    @PostMapping("/cash")
    public TransactionDetail addCash(@RequestBody CashEntry body) { return commands.addCash(user.id(), body); }

    /** A row missing from a statement: manual, flagged, with a mandatory reason (G-DATA-02). */
    @PostMapping("/transactions/missing")
    public TransactionDetail addMissing(@RequestBody TransactionCommands.MissingEntry body) { return commands.addMissing(user.id(), body); }

    /** Partial update: only the keys present are changed, so the body stays a map (a missing key and a null value mean different things). */
    @PatchMapping("/transactions/{id}")
    public TransactionDetail patch(@PathVariable long id, @RequestBody Map<String, Object> body) { return commands.patch(user.id(), id, body); }

    /** Link (or unlink, investmentId = null) many transactions to a holding; optionally set their type too. */
    @PostMapping("/transactions/link-investment")
    public LinkResult linkInvestment(@RequestBody LinkInvestmentRequest body) { return commands.linkInvestment(user.id(), body); }

    @DeleteMapping("/transactions/{id}")
    public Deleted delete(@PathVariable long id) { return commands.delete(user.id(), id); }

    /** "Apply to all from this counterparty": stores a user rule, re-applies it to rows nobody edited by hand. */
    @PostMapping("/transactions/{id}/apply-to-counterparty")
    public RuleCreated applyToCounterparty(@PathVariable long id) { return commands.applyToCounterparty(user.id(), id); }

    // ---- self transfers

    /** Rows that could be the other side of this self transfer (same amount, opposite direction, another of your accounts). */
    @GetMapping("/transactions/{id}/transfer-candidates")
    public List<Map<String, Object>> transferCandidates(@PathVariable long id) { return commands.transferCandidates(user.id(), id); }

    /** Link this row and {"peerId": n} as the two sides of one self transfer. */
    @PostMapping("/transactions/{id}/transfer-link")
    public TransactionDetail linkTransfer(@PathVariable long id, @RequestBody PeerRequest body) { return commands.linkTransfer(user.id(), id, body); }

    /** Unlink this row from the other side of its self transfer. Both stay self transfers. */
    @DeleteMapping("/transactions/{id}/transfer-link")
    public TransactionDetail unlinkTransfer(@PathVariable long id) { return commands.unlinkTransfer(user.id(), id); }

    /** Re-run self-transfer pairing for the selected user (also runs after every import and every type change). */
    @PostMapping("/transactions/match-transfers")
    public MatchResult matchTransfers() { return commands.matchTransfers(user.id()); }

    // ---- flag for review

    /** Flag a transaction for review, or change the note on one that is already flagged. Body: {"note": "..."} (optional). */
    @PutMapping("/transactions/{id}/flag")
    public TransactionDetail flag(@PathVariable long id, @RequestBody(required = false) FlagRequest body) { return commands.flag(user.id(), id, body); }

    /** Resolve (un-flag) a transaction. Kept in the edit history, with the note it had. */
    @DeleteMapping("/transactions/{id}/flag")
    public TransactionDetail resolveFlag(@PathVariable long id) { return commands.resolveFlag(user.id(), id); }
}
