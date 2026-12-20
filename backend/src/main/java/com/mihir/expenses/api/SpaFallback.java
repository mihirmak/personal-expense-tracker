package com.mihir.expenses.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** G-OPS-04: when the built UI is bundled, deep links such as /transactions load index.html and react-router takes over. */
@Controller
public class SpaFallback {
    @GetMapping("/{path:^(?!api$)[^.]+$}")
    public String index() { return "forward:/index.html"; }
}
