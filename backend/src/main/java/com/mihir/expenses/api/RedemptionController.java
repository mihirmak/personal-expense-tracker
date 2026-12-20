package com.mihir.expenses.api;

import com.mihir.expenses.investments.RedemptionService;
import java.util.*;
import static com.mihir.expenses.investments.RedemptionService.*;
import org.springframework.web.bind.annotation.*;

/** Thin adapter over {@link RedemptionService}: HTTP in, one call, JSON out. */
@RestController
@RequestMapping("/api")
public class RedemptionController {
    private final RedemptionService service;
    private final CurrentUser user;

    public RedemptionController(RedemptionService service, CurrentUser user) { this.service = service; this.user = user; }

    @GetMapping("/investments/{id}/redemptions")
    public List<Redemption> list(@PathVariable long id) {
        return service.list(user.id(), id);
    }

    @GetMapping("/redemptions/{txnId}")
    public RedemptionDetail get(@PathVariable long txnId) {
        return service.get(user.id(), txnId);
    }

    @PutMapping("/redemptions/{txnId}/pairs")
    public RedemptionDetail pair(@PathVariable long txnId, @RequestBody PairRequest body) {
        return service.pair(user.id(), txnId, body);
    }

    @DeleteMapping("/redemptions/{txnId}/pairs")
    public RedemptionDetail automatic(@PathVariable long txnId) {
        return service.automatic(user.id(), txnId);
    }

}
