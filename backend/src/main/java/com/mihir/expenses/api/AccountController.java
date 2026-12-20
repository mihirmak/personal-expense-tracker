package com.mihir.expenses.api;

import com.mihir.expenses.accounts.AccountRepository;
import com.mihir.expenses.accounts.AccountRepository.AccountView;
import com.mihir.expenses.accounts.AccountRepository.Category;
import com.mihir.expenses.accounts.AccountRepository.NewAccount;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** Thin adapter: HTTP in, {@link AccountRepository} call, typed JSON out. */
@RestController
@RequestMapping("/api")
public class AccountController {
    private final AccountRepository accounts;
    private final CurrentUser user;

    public AccountController(AccountRepository accounts, CurrentUser user) { this.accounts = accounts; this.user = user; }

    @GetMapping("/accounts")
    public List<AccountView> list() { return accounts.list(user.id()); }

    @PostMapping("/accounts")
    public Map<String, Object> add(@RequestBody NewAccount body) { return Map.of("id", accounts.add(user.id(), body)); }

    @GetMapping("/categories")
    public List<Category> categories() { return accounts.categories(user.id()); }

    public record NewCategory(String name, String kind) {}

    @PostMapping("/categories")
    public Map<String, Object> addCategory(@RequestBody NewCategory body) { return Map.of("id", accounts.addCategory(user.id(), body.name(), body.kind() == null ? "expense" : body.kind())); }

    @PatchMapping("/categories/{id}")
    public Map<String, Object> renameCategory(@PathVariable long id, @RequestBody NewCategory body) { accounts.renameCategory(user.id(), id, body.name()); return Map.of("id", id); }

    @DeleteMapping("/categories/{id}")
    public Map<String, Object> deleteCategory(@PathVariable long id) { accounts.deleteCategory(user.id(), id); return Map.of("deleted", id); }
}
