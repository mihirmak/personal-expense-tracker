package com.mihir.expenses.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LocalOnlyFilterTest {
    private static String check(String host, String origin, String user) {
        return LocalOnlyFilter.violation(host, origin, user).orElse("OK");
    }

    @Test void loopbackHostsWithAnyPortPass() {
        assertThat(check("localhost:8080", null, "1")).isEqualTo("OK");
        assertThat(check("localhost:5173", "http://localhost:5173", "1")).isEqualTo("OK");   // Vite dev server proxy
        assertThat(check("127.0.0.1:8080", "http://127.0.0.1:8080", "2")).isEqualTo("OK");
        assertThat(check("[::1]:8080", "http://[::1]:5173", "1")).isEqualTo("OK");
        assertThat(check("LOCALHOST", null, "1")).isEqualTo("OK");
    }

    @Test void rebindingHostIsRefused() {
        assertThat(check("evil.example.com", null, "1")).startsWith("Forbidden");
        assertThat(check("evil.example.com:8080", "http://evil.example.com:8080", "1")).startsWith("Forbidden");
        assertThat(check("localhost.evil.com", null, "1")).startsWith("Forbidden");
        assertThat(check("127.0.0.1.evil.com:80", null, "1")).startsWith("Forbidden");
        assertThat(check(null, null, "1")).startsWith("Forbidden");
        assertThat(check("192.168.1.20:8080", null, "1")).startsWith("Forbidden");
    }

    @Test void crossSiteOriginIsRefused() {
        assertThat(check("localhost:8080", "https://evil.example.com", "1")).startsWith("Forbidden");
        assertThat(check("localhost:8080", "null", "1")).startsWith("Forbidden");
        assertThat(check("localhost:8080", "http://localhost.evil.com", "1")).startsWith("Forbidden");
        assertThat(check("localhost:8080", "file://", "1")).startsWith("Forbidden");
        assertThat(check("localhost:8080", "not a url", "1")).startsWith("Forbidden");
    }

    @Test void userHeaderIsMandatory() {
        assertThat(check("localhost:8080", null, null)).startsWith("Missing");
        assertThat(check("localhost:8080", null, "  ")).startsWith("Missing");
    }
}
