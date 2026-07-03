package com.example.accountservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private String txnJson(String eventId, String type, String amount, String ts) {
        return """
            {"eventId":"%s","type":"%s","amount":%s,"currency":"USD","eventTimestamp":"%s"}
            """.formatted(eventId, type, amount, ts);
    }

    @Test
    void firstSubmissionReturns201AndDuplicateReturns200() throws Exception {
        mockMvc.perform(post("/accounts/acct-int-1/transactions")
                        .contentType("application/json")
                        .content(txnJson("evt-1", "CREDIT", "10.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.duplicate").value(false));

        mockMvc.perform(post("/accounts/acct-int-1/transactions")
                        .contentType("application/json")
                        .content(txnJson("evt-1", "CREDIT", "10.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));
    }

    @Test
    void negativeAmountIsRejected() throws Exception {
        mockMvc.perform(post("/accounts/acct-int-2/transactions")
                        .contentType("application/json")
                        .content(txnJson("evt-2", "CREDIT", "-5.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void balanceForUnknownAccountReturns404() throws Exception {
        mockMvc.perform(get("/accounts/does-not-exist/balance"))
                .andExpect(status().isNotFound());
    }

    @Test
    void healthEndpointReportsUp() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
