package com.mihir.expenses.api;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/users")
public class UserController {
    private final UserService users;
    private final DemoService demo;
    public UserController(UserService users, DemoService demo) { this.users = users; this.demo = demo; }

    /** Sample data for trying the app: creates a separate demo user (409 if it already exists). */
    @PostMapping("/demo")
    public UserService.UserView demo() { return demo.create(); }

    @GetMapping
    public List<UserService.UserView> list() { return users.list(); }

    @PostMapping
    public UserService.UserView add(@RequestBody Map<String, String> b) { return users.add(b); }

    @PatchMapping("/{id}")
    public UserService.UserView update(@PathVariable long id, @RequestBody Map<String, String> b) { return users.update(id, b); }
}
