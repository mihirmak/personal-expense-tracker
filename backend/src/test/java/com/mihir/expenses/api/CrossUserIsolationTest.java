package com.mihir.expenses.api;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
 * Two people share one database. Whatever user 1 creates, user 2 must neither see nor change, through any endpoint:
 * lookups by id answer 404 (not 403, so existence is not leaked) and lists/reports are empty.
 * Each check first proves the thing exists for its owner, so a pass cannot come from the data never having been created.
 */
@SpringBootTest(properties = "tracker.backup.enabled=false")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CrossUserIsolationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("tracker.db-path", () -> {
            try { return Files.createTempDirectory("tracker-iso").resolve("t.db").toString(); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        });
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    long other;      // user 2
    long txnId;      // user 1's cash transaction
    long holdingId;  // user 1's investment
    long billId;     // user 1's bill

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, long user) {
        return b.header("Host", "localhost").header("X-User-Id", String.valueOf(user));
    }

    private long idOf(String body) throws Exception { return json.readTree(body).get("id").asLong(); }

    private String body(MockHttpServletRequestBuilder b) throws Exception {
        return mvc.perform(b).andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString();
    }

    @BeforeAll
    void createTheData() throws Exception {
        other = idOf(body(as(post("/api/users"), 1).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Second Person\"}")));
        txnId = idOf(body(as(post("/api/cash"), 1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientRequestId\":\"iso-1\",\"amount\":\"250\",\"date\":\"2026-12-01\",\"direction\":\"spent\",\"payee\":\"Chai\"}")));
        holdingId = idOf(body(as(post("/api/investments"), 1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientRequestId\":\"iso-h\",\"kind\":\"other\",\"institution\":\"Somewhere\",\"name\":\"Private holding\",\"invested\":\"1000\"}")));
        billId = idOf(body(as(post("/api/bills"), 1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"receiverName\":\"Power Co\",\"name\":\"Electricity\",\"frequency\":\"monthly\",\"dueDay\":5}")));
    }

    // ------------------------------------------------------------------ the owner can see it (controls)

    @Test void theOwnerSeesEverything() throws Exception {
        mvc.perform(as(get("/api/transactions/" + txnId), 1)).andExpect(status().isOk());
        mvc.perform(as(get("/api/investments/" + holdingId), 1)).andExpect(status().isOk());
        mvc.perform(as(get("/api/bills/" + billId), 1)).andExpect(status().isOk());
        mvc.perform(as(get("/api/investments"), 1)).andExpect(jsonPath("$[*].name", hasItem("Private holding")));
    }

    // ------------------------------------------------------------------ the other user cannot reach it by id

    @Test void transactionsByIdAre404() throws Exception {
        mvc.perform(as(get("/api/transactions/" + txnId), other)).andExpect(status().isNotFound());
        mvc.perform(as(patch("/api/transactions/" + txnId), other).contentType(MediaType.APPLICATION_JSON).content("{\"description\":\"mine now\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/transactions/" + txnId), other)).andExpect(status().isNotFound());
        // either refused, or answered with nothing to offer: it must never list candidates built from someone else's row
        var candidates = mvc.perform(as(get("/api/transactions/" + txnId + "/transfer-candidates"), other)).andReturn().getResponse();
        org.junit.jupiter.api.Assertions.assertTrue(candidates.getStatus() / 100 == 4 || (candidates.getStatus() == 200 && "[]".equals(candidates.getContentAsString())),
                "status " + candidates.getStatus() + " body " + candidates.getContentAsString());
        mvc.perform(as(get("/api/transactions/" + txnId), 1)).andExpect(jsonPath("$.description").doesNotExist());   // untouched
    }

    @Test void holdingsByIdAre404() throws Exception {
        mvc.perform(as(get("/api/investments/" + holdingId), other)).andExpect(status().isNotFound());
        mvc.perform(as(post("/api/investments/" + holdingId + "/valuations"), other).contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientRequestId\":\"x\",\"asOf\":\"2026-12-01\",\"value\":\"5\"}")).andExpect(status().isNotFound());
        mvc.perform(as(get("/api/investments/" + holdingId + "/cell/invested"), other)).andExpect(status().is4xxClientError());
    }

    @Test void billsByIdAre404() throws Exception {
        mvc.perform(as(get("/api/bills/" + billId), other)).andExpect(status().isNotFound());
        mvc.perform(as(patch("/api/bills/" + billId), other).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"stolen\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(as(delete("/api/bills/" + billId), other)).andExpect(status().isNotFound());
        mvc.perform(as(put("/api/bills/" + billId + "/payments/" + txnId), other).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().is4xxClientError());
        mvc.perform(as(get("/api/bills/" + billId), 1)).andExpect(jsonPath("$.name").value("Electricity"));   // still there, unchanged
    }

    // ------------------------------------------------------------------ lists and reports show nothing of it

    @Test void listsAreEmptyForTheOtherUser() throws Exception {
        mvc.perform(as(get("/api/transactions"), other)).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(as(get("/api/investments"), other)).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(as(get("/api/bills"), other)).andExpect(jsonPath("$.bills", hasSize(0)));
        mvc.perform(as(get("/api/bills/review"), other)).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(as(get("/api/money-flow"), other)).andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(as(get("/api/accounts"), other)).andExpect(jsonPath("$", hasSize(1)));   // only their own cash account
    }

    @Test void theOwnersReportsDoCountIt() throws Exception {
        mvc.perform(as(get("/api/money-flow"), 1)).andExpect(jsonPath("$[*].spendPaise", hasItem(25000)));
    }

    private static MockHttpServletRequestBuilder put(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(url);
    }
}
