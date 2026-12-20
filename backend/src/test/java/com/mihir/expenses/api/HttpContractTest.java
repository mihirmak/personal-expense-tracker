package com.mihir.expenses.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThanOrEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * What a client actually sees over HTTP, through the real filter chain and exception handler: the local-only guard,
 * the required user header, and that mistakes by the caller come back as 4xx with a JSON {"error": ...}, never a 500 or an error page.
 */
@SpringBootTest(properties = "tracker.backup.enabled=false")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HttpContractTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("tracker.db-path", () -> {
            try { return Files.createTempDirectory("tracker-http").resolve("t.db").toString(); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
    }

    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    /** A request as the app's own UI sends it: loopback host, and the selected user. */
    static MockHttpServletRequestBuilder asUser(MockHttpServletRequestBuilder b, long userId) {
        return b.header("Host", "localhost:8080").header("X-User-Id", String.valueOf(userId));
    }

    // ------------------------------------------------------------------ the guard

    @Test void statusAnswersForALocalCallerWithAUser() throws Exception {
        mvc.perform(asUser(get("/api/status"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.schemaVersion").value(25))
                .andExpect(jsonPath("$.accounts").isArray());
    }

    @Test void exportReturnsTheUsersDataAsOneDocument() throws Exception {
        mvc.perform(asUser(get("/api/export"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value(1))
                .andExpect(jsonPath("$.accounts").isArray())
                .andExpect(jsonPath("$.transactions").isArray())
                .andExpect(jsonPath("$.investments").isArray());
    }

    @Test void aMissingStatementRowNeedsAReasonAndAnOwnedAccount() throws Exception {
        long acct = jdbc.sql("SELECT id FROM accounts WHERE user_id = 1 LIMIT 1").query(Long.class).single();
        String body = "{\"clientRequestId\":\"m-1\",\"accountId\":\"%d\",\"direction\":\"debit\",\"amount\":\"250.00\",\"date\":\"2026-12-01\",\"payee\":\"Shop\",\"reason\":\"%s\"}";
        mvc.perform(asUser(post("/api/transactions/missing"), 1).contentType(MediaType.APPLICATION_JSON).content(body.formatted(acct, "")))
                .andExpect(status().isBadRequest());
        mvc.perform(asUser(post("/api/transactions/missing"), 1).contentType(MediaType.APPLICATION_JSON).content(body.formatted(acct + 9999, "bank omitted it")))
                .andExpect(status().isNotFound());
        for (int i = 0; i < 2; i++)   // idempotent: the same request id adds one row
            mvc.perform(asUser(post("/api/transactions/missing"), 1).contentType(MediaType.APPLICATION_JSON).content(body.formatted(acct, "bank omitted it")))
                    .andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT COUNT(*) FROM transactions WHERE client_request_id = 'm-1' AND source = 'manual' AND flagged_at IS NOT NULL").query(Long.class).single()).isEqualTo(1L);
    }

    @Test void theDemoUserIsCreatedOnceWithItsOwnData() throws Exception {
        mvc.perform(asUser(post("/api/users/demo"), 1)).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Demo (sample data)"));
        mvc.perform(asUser(post("/api/users/demo"), 1)).andExpect(status().isConflict());
        org.assertj.core.api.Assertions.assertThat(jdbc.sql("SELECT COUNT(*) FROM transactions t JOIN accounts a ON a.id = t.account_id JOIN users u ON u.id = a.user_id WHERE u.name = 'Demo (sample data)'").query(Long.class).single()).isEqualTo(42L);
    }

    @Test void aCallWithoutTheUserHeaderIsRejected() throws Exception {
        mvc.perform(get("/api/status").header("Host", "localhost:8080"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("X-User-Id")));
    }

    @Test void aForeignHostIsForbidden() throws Exception {
        mvc.perform(get("/api/status").header("Host", "evil.example").header("X-User-Id", "1"))
                .andExpect(status().isForbidden());
    }

    @Test void aCrossSiteOriginIsForbidden() throws Exception {
        mvc.perform(asUser(get("/api/status"), 1).header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
    }

    @Test void aLoopbackOriginIsFine() throws Exception {
        mvc.perform(asUser(get("/api/status"), 1).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk());
    }

    @Test void anUnknownUserIsA400NotA500() throws Exception {
        mvc.perform(asUser(get("/api/status"), 9999))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Unknown user")));
    }

    @Test void aGarbageUserHeaderIsA400() throws Exception {
        mvc.perform(get("/api/status").header("Host", "localhost").header("X-User-Id", "abc"))
                .andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ the caller's mistakes are 4xx with a message

    @Test void aMalformedNumberInTheQueryIsA400() throws Exception {
        mvc.perform(asUser(get("/api/transactions").param("limit", "lots"), 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("limit")));
    }

    @Test void aHugeLimitIsClampedNotHonoured() throws Exception {
        mvc.perform(asUser(get("/api/transactions").param("limit", "1000000"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(lessThanOrEqualTo(500))));
    }

    @Test void anInvalidDateInABodyIsA400() throws Exception {
        mvc.perform(asUser(post("/api/cash"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"c1\",\"amount\":\"10\",\"date\":\"31-02-2026\",\"direction\":\"spent\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("date")));
    }

    @Test void aBodyThatIsNotJsonIsA400() throws Exception {
        mvc.perform(asUser(post("/api/cash"), 1).contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test void aNonNumericIdInThePathIsA400() throws Exception {
        mvc.perform(asUser(get("/api/imports/abc"), 1)).andExpect(status().isBadRequest());
    }

    @Test void anImportThatDoesNotExistIs404() throws Exception {
        mvc.perform(asUser(get("/api/imports/424242"), 1))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test void anUnrecognisedFileIsRefusedWithAMessage() throws Exception {
        org.springframework.mock.web.MockMultipartFile junk =
                new org.springframework.mock.web.MockMultipartFile("file", "x.xls", "application/octet-stream", "not a statement".getBytes());
        mvc.perform(asUser(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/imports").file(junk), 1))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error", containsString("Unrecognised file")));
    }

    // ------------------------------------------------------------------ accounts: typed request and response

    @Test void anAccountCanBeAddedAndListedWithTheFieldsTheUiReads() throws Exception {
        mvc.perform(asUser(post("/api/accounts"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"institution\":\" axis \",\"displayName\":\"Axis Savings\",\"last4\":\"4321\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNumber());
        mvc.perform(asUser(get("/api/accounts"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.displayName == 'Axis Savings')].institution").value("AXIS"))
                .andExpect(jsonPath("$[?(@.displayName == 'Axis Savings')].kind").value("savings"))
                .andExpect(jsonPath("$[?(@.displayName == 'Axis Savings')].last4").value("4321"))
                .andExpect(jsonPath("$[?(@.displayName == 'Axis Savings')].balancePaise").value((Object) null));
    }

    @Test void aBadAccountRequestIsA400WithTheSameMessages() throws Exception {
        mvc.perform(asUser(post("/api/accounts"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"institution\":\"AXIS\",\"displayName\":\"x\",\"kind\":\"crypto\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("kind must be")));
        mvc.perform(asUser(post("/api/accounts"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"institution\":\"AXIS\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("required")));
    }

    @Test void categoriesListIdNameAndKind() throws Exception {
        mvc.perform(asUser(get("/api/categories"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").isNumber())
                .andExpect(jsonPath("$[0].name").isString())
                .andExpect(jsonPath("$[0].kind").isString());
    }

    // ------------------------------------------------------------------ transactions: typed read side

    @Test void aTransactionReadsBackFlatWithItsEditsAndShowsUpInTheList() throws Exception {
        String res = mvc.perform(asUser(post("/api/cash"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"contract-1\",\"direction\":\"paid\",\"amount\":\"120.50\",\"date\":\"2026-12-01\",\"payee\":\"Chai\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amountPaise").value(12050))
                .andExpect(jsonPath("$.direction").value("debit"))
                .andExpect(jsonPath("$.counterpartyName").value("Chai"))
                .andExpect(jsonPath("$.txnType").value("expense"))
                .andExpect(jsonPath("$.edits").isArray())
                .andExpect(jsonPath("$.transaction").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(res).get("id").asLong();
        mvc.perform(asUser(get("/api/transactions/" + id), 1)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(asUser(get("/api/transactions").param("search", "Chai"), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").isNumber())
                .andExpect(jsonPath("$.flaggedCount").isNumber())
                .andExpect(jsonPath("$.items[0].counterpartyName").value("Chai"));
        mvc.perform(asUser(get("/api/transactions/by-ids").param("ids", "#" + id), 1)).andExpect(jsonPath("$", hasSize(1)));
    }

    // ------------------------------------------------------------------ transactions: typed writes

    private long cash(String requestId, String amount) throws Exception {
        String res = mvc.perform(asUser(post("/api/cash"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"" + requestId + "\",\"direction\":\"paid\",\"amount\":" + amount + ",\"date\":\"2026-12-02\",\"payee\":\"Auto\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(res).get("id").asLong();
    }

    @Test void aCashEntryIsIdempotentAndAcceptsANumericAmount() throws Exception {
        long a = cash("contract-w1", "45.5");   // a JSON number, not a string
        long b = cash("contract-w1", "45.5");   // the same request again
        org.junit.jupiter.api.Assertions.assertEquals(a, b);
        mvc.perform(asUser(get("/api/transactions/" + a), 1)).andExpect(jsonPath("$.amountPaise").value(4550));
    }

    @Test void flaggingResolvingAndDeletingGoThroughTheTypedEndpoints() throws Exception {
        long id = cash("contract-w2", "10");
        mvc.perform(asUser(put("/api/transactions/" + id + "/flag"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"note\":\"check this\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reviewNote").value("check this")).andExpect(jsonPath("$.flaggedAt").isString());
        mvc.perform(asUser(put("/api/transactions/" + id + "/flag"), 1)).andExpect(status().isOk());   // no body at all
        mvc.perform(asUser(delete("/api/transactions/" + id + "/flag"), 1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.flaggedAt").value((Object) null)).andExpect(jsonPath("$.edits").isArray());
        mvc.perform(asUser(patch("/api/transactions/" + id), 1).contentType(MediaType.APPLICATION_JSON).content("{\"description\":\"lunch\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.description").value("lunch"));
        mvc.perform(asUser(patch("/api/transactions/" + id), 1).contentType(MediaType.APPLICATION_JSON).content("{\"bogus\":1}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(asUser(delete("/api/transactions/" + id), 1)).andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(id));
        mvc.perform(asUser(get("/api/transactions/" + id), 1)).andExpect(status().isOk());   // soft delete: still readable by id
    }

    @Test void linkInvestmentValidatesItsBody() throws Exception {
        mvc.perform(asUser(post("/api/transactions/link-investment"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(containsString("ids is required")));
        mvc.perform(asUser(post("/api/transactions/link-investment"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[999999],\"investmentId\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.missing[0]").value(999999)).andExpect(jsonPath("$.updated").isArray());
    }

    @Test void matchingTransfersReportsCounts() throws Exception {
        mvc.perform(asUser(post("/api/transactions/match-transfers"), 1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paired").isNumber())
                .andExpect(jsonPath("$.stillUnpaired").isNumber()).andExpect(jsonPath("$.unpaired").isArray());
    }

    // ------------------------------------------------------------------ reports: typed responses

    @Test void reportsKeepTheShapeTheUiReads() throws Exception {
        cash("contract-r1", "200");   // one spend in December 2026 so the reports have a month
        mvc.perform(asUser(get("/api/money-flow"), 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].month").isString()).andExpect(jsonPath("$[0].spendPaise").isNumber())
                .andExpect(jsonPath("$[0].ppfInterestPaise").isNumber()).andExpect(jsonPath("$[0].countedCount").isNumber());
        mvc.perform(asUser(get("/api/money-flow/2026-12/spend"), 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].netPaise").isNumber()).andExpect(jsonPath("$[0].txnType").isString());
        mvc.perform(asUser(get("/api/sanity"), 1)).andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        mvc.perform(asUser(get("/api/period-report").param("from", "2026-12-01").param("to", "2026-12-31"), 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-12-01")).andExpect(jsonPath("$.to").value("2026-12-31"))
                .andExpect(jsonPath("$.totals.spendPaise").isNumber()).andExpect(jsonPath("$.totals.ppfInterestPaise").isNumber())
                .andExpect(jsonPath("$.byMonth[0].month").value("2026-12")).andExpect(jsonPath("$.byMonth[0].spendPaise").isNumber())
                .andExpect(jsonPath("$.spendByCategory").isArray()).andExpect(jsonPath("$.incomeByCategory").isArray());
        mvc.perform(asUser(get("/api/period-report/bounds"), 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.firstDate").isString()).andExpect(jsonPath("$.lastDate").isString());
        mvc.perform(asUser(get("/api/period-report/transactions").param("from", "2026-12-01").param("to", "2026-12-31").param("kind", "spend"), 1))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].amountPaise").isNumber());
    }

    // ------------------------------------------------------------------ investments: typed request and response

    @Test void aHoldingCanBeAddedValuedAndDrilledInto() throws Exception {
        String res = mvc.perform(asUser(post("/api/investments"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"contract-inv-1\",\"kind\":\"fd\",\"institution\":\"HDFC\",\"name\":\"Contract FD\","
                                + "\"invested\":\"10000\",\"interestRate\":\"7.5\",\"currentValue\":\"10500\",\"asOf\":\"2026-12-01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Contract FD"))
                .andExpect(jsonPath("$.interestRateBps").value(750))
                .andExpect(jsonPath("$.latestValuePaise").value(1050000))
                .andExpect(jsonPath("$.valuations[0].valuePaise").value(1050000))
                .andExpect(jsonPath("$.companies").isArray())
                .andExpect(jsonPath("$.holding").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(res).get("id").asLong();
        mvc.perform(asUser(get("/api/investments"), 1)).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == " + id + ")].investedPaise").value(1000000));
        mvc.perform(asUser(get("/api/investments/" + id + "/cell/value"), 1)).andExpect(status().isOk()).andExpect(jsonPath("$[0].valuePaise").value(1050000));
        mvc.perform(asUser(get("/api/investments/" + id + "/cell/invested"), 1)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].txnType").value("opening balance")).andExpect(jsonPath("$[0].netPaise").value(1000000));
        mvc.perform(asUser(post("/api/investments/" + id + "/valuations"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"contract-val-2\",\"asOf\":\"2026-12-15\",\"value\":\"10600\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.latestValuePaise").value(1060000));
        mvc.perform(asUser(put("/api/investments/" + id + "/terms"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"interestRate\":\"8\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.interestRateBps").value(800));
        mvc.perform(asUser(post("/api/investments/" + id + "/contributions"), 1).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"clientRequestId\":\"contract-con-1\",\"amount\":\"500\",\"date\":\"2026-12-10\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(asUser(post("/api/investments"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"fd\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(containsString("is required")));
    }

    // ------------------------------------------------------------------ the published API description

    /**
     * docs/openapi.json is the contract the frontend types are generated from. The test fails when the API changed and the
     * file did not; regenerate it with UPDATE_OPENAPI=1 (scripts/check.sh --update-api), then run `npm run gen:api` in frontend/.
     */
    @Test void theOpenApiDescriptionMatchesTheCommittedOne() throws Exception {
        String raw = mvc.perform(asUser(get("/api/openapi"), 1)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper()
                .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(raw);
        tree.remove("servers");                      // the host the test happens to run on
        String spec = mapper.writeValueAsString(mapper.treeToValue(tree, Object.class)) + "\n";
        java.nio.file.Path file = java.nio.file.Path.of("..", "docs", "openapi.json");
        if (System.getenv("UPDATE_OPENAPI") != null || !Files.exists(file)) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, spec);
            return;
        }
        org.junit.jupiter.api.Assertions.assertEquals(Files.readString(file), spec,
                "The API changed but docs/openapi.json did not. Run scripts/check.sh --update-api and commit the result.");
    }

    @Test void categoriesAreSharedPlusYourOwnAndNeverSeenByAnotherUser() throws Exception {
        jdbc.sql("INSERT OR IGNORE INTO users (id, name) VALUES (7, 'Cat Tester')").update();
        String body = "{\"name\":\"Pets\",\"kind\":\"expense\"}";
        mvc.perform(asUser(post("/api/categories"), 1).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        mvc.perform(asUser(post("/api/categories"), 1).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
        mvc.perform(asUser(post("/api/categories"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"food\"}")).andExpect(status().isConflict());   // clashes with the shared Food
        mvc.perform(asUser(get("/api/categories"), 1)).andExpect(jsonPath("$[?(@.name=='Pets')]").isNotEmpty());
        mvc.perform(asUser(get("/api/categories"), 7)).andExpect(jsonPath("$[?(@.name=='Pets')]").isEmpty());
        mvc.perform(asUser(post("/api/categories"), 7).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());   // same name, different user
        long petsOfOne = jdbc.sql("SELECT id FROM categories WHERE name = 'Pets' AND user_id = 1").query(Long.class).single();
        mvc.perform(asUser(patch("/api/categories/" + petsOfOne), 7).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"X\"}")).andExpect(status().isNotFound());
        mvc.perform(asUser(delete("/api/categories/" + petsOfOne), 1)).andExpect(status().isOk());
        long food = jdbc.sql("SELECT id FROM categories WHERE name = 'Food' AND user_id IS NULL").query(Long.class).single();
        mvc.perform(asUser(delete("/api/categories/" + food), 1)).andExpect(status().isNotFound());   // shared ones are read-only
    }
}
