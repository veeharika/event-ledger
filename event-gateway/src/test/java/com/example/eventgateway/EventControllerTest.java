package com.example.eventgateway;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import  org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EventControllerTest {

    static WireMockServer wireMockServer = new WireMockServer(0);

    @DynamicPropertySource
    static void accountServiceUrl(DynamicPropertyRegistry registry) {
        wireMockServer.start();
        registry.add("account-service.base-url", () -> "http://localhost:" + wireMockServer.port());
    }

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        wireMockServer.resetAll();
        // Default happy-path stub: Account Service accepts any transaction.
        wireMockServer.stubFor(post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"eventId\":\"placeholder\",\"accountId\":\"acct\",\"resultingBalance\":100.00,\"duplicate\":false}")));
    }

    @AfterEach
    void tearDown() {
        wireMockServer.stop();
    }

    private String eventJson(String eventId, String accountId, String type, String amount, String ts) {
        return """
            {"eventId":"%s","accountId":"%s","type":"%s","amount":%s,"currency":"USD","eventTimestamp":"%s"}
            """.formatted(eventId, accountId, type, amount, ts);
    }

    @Test
    void submittingNewEventReturns201() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .contentType("application/json")
                        .content(eventJson("evt-100", "acct-100", "CREDIT", "50.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void duplicateEventIdReturns200WithoutReapplying() throws Exception {
        String body = eventJson("evt-101", "acct-101", "CREDIT", "50.00", "2026-01-01T00:00:00Z");

        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json").content(body))
                .andExpect(status().isCreated());

        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicate").value(true));

        // Only one call should have reached the Account Service.
        wireMockServer.verify(1, postRequestedFor(urlMatching("/accounts/.*/transactions")));
    }

    @Test
    void missingRequiredFieldIsRejected() throws Exception {
        String body = """
            {"accountId":"acct-102","type":"CREDIT","amount":10.00,"currency":"USD","eventTimestamp":"2026-01-01T00:00:00Z"}
            """;
        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void zeroAmountIsRejected() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .contentType("application/json")
                        .content(eventJson("evt-103", "acct-103", "CREDIT", "0", "2026-01-01T00:00:00Z")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownEventTypeIsRejected() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .contentType("application/json")
                        .content(eventJson("evt-104", "acct-104", "TRANSFER", "10.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void eventsAreListedInChronologicalOrderRegardlessOfArrivalOrder() throws Exception {
        // Later event arrives first
        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json")
                        .content(eventJson("evt-later", "acct-105", "CREDIT", "10.00", "2026-01-10T00:00:00Z")))
                .andExpect(status().isCreated());
        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json")
                        .content(eventJson("evt-earlier", "acct-105", "CREDIT", "20.00", "2026-01-01T00:00:00Z")))
                .andExpect(status().isCreated());

        mockMvc.perform(MockMvcRequestBuilders.get("/events").param("account", "acct-105"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventId").value("evt-earlier"))
                .andExpect(jsonPath("$[1].eventId").value("evt-later"));
    }

    @Test
    void getUnknownEventReturns404() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.get("/events/does-not-exist"))
                .andExpect(status().isNotFound());
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
