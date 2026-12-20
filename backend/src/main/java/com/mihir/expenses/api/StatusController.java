package com.mihir.expenses.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/status")
public class StatusController {
    private final StatusService status;
    private final CurrentUser user;

    public StatusController(StatusService status, CurrentUser user) { this.status = status; this.user = user; }

    @GetMapping
    public StatusService.StatusView status() { return status.status(user.id()); }
}
