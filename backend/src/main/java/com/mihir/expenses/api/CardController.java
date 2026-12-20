package com.mihir.expenses.api;

import com.mihir.expenses.cards.CardPaymentMatcher;
import com.mihir.expenses.cards.CardPaymentMatcher.*;
import java.util.List;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

/** Credit-card statements and the links between card statements and the savings-account payments that settle them. */
@RestController
@RequestMapping("/api")
public class CardController {
    private final CardPaymentMatcher matcher;
    private final CurrentUser user;
    private final TransactionTemplate tx;

    public CardController(CardPaymentMatcher matcher, CurrentUser user, TransactionTemplate tx) { this.matcher = matcher; this.user = user; this.tx = tx; }

    /** Every card with its statements, itemised totals, linked payments and what is still unpaid. */
    @GetMapping("/cards")
    public List<CardView> cards() { return matcher.cards(user.id()); }

    /** The transactions itemised on one card statement. */
    @GetMapping("/card-statements/{id}/transactions")
    public List<CardTxnView> statementTransactions(@PathVariable long id) { return matcher.statementTransactions(user.id(), id); }

    /** Statements still waiting for a payment, with the debits that look like it. */
    @GetMapping("/card-payments/review")
    public List<CardReviewView> review() { return matcher.review(user.id()); }

    /** Savings debits that can be linked to a statement by hand (any type or amount); {@code q} searches narration or amount, {@code all=true} lifts the date window. */
    @GetMapping("/card-statements/{id}/payment-options")
    public List<CardPaymentOption> paymentOptions(@PathVariable long id, @RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean all) {
        return matcher.paymentOptions(user.id(), id, q, all);
    }

    @PostMapping("/card-payments/match")
    public List<CardView> match() { long uid = user.id(); tx.executeWithoutResult(s -> matcher.run(uid)); return matcher.cards(uid); }

    /** Card side or savings side of the links for one transaction (see CardPaymentMatcher.forTransaction). */
    @GetMapping("/transactions/{id}/card-link")
    public CardLinkView forTransaction(@PathVariable long id) { return matcher.forTransaction(user.id(), id); }

    /** statementId is required; amountPaise is optional (the whole remainder by default); retype is needed when the payment is not typed as a card bill. */
    public record CardLinkRequest(Long statementId, Long amountPaise, Boolean retype) {}

    @PutMapping("/transactions/{id}/card-link")
    public CardLinkView link(@PathVariable long id, @RequestBody CardLinkRequest b) {
        if (b.statementId() == null) throw new IllegalArgumentException("statementId is required");
        long uid = user.id(), statementId = b.statementId();
        Long amount = b.amountPaise();
        boolean retype = Boolean.TRUE.equals(b.retype());
        tx.executeWithoutResult(s -> matcher.link(uid, id, statementId, amount, retype));
        return matcher.forTransaction(user.id(), id);
    }

    @DeleteMapping("/transactions/{id}/card-link")
    public CardLinkView unlink(@PathVariable long id) {
        long uid = user.id();
        tx.executeWithoutResult(s -> matcher.unlink(uid, id));
        return matcher.forTransaction(user.id(), id);
    }

    /** Hand a payment back to automatic matching. */
    @PostMapping("/transactions/{id}/card-link/automatic")
    public CardLinkView automatic(@PathVariable long id) {
        long uid = user.id();
        tx.executeWithoutResult(s -> matcher.automatic(uid, id));
        return matcher.forTransaction(user.id(), id);
    }
}
