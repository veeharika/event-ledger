package com.example.eventgateway;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Verifies requirement #3 (trace propagation) and #5/#6 (resiliency + graceful degradation)
 * by standing in a WireMock server for the Account Service and controlling its behavior directly.
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ResiliencyAndTracingTest {

    static WireMockServer wireMockServer = new WireMockServer(0);

    @DynamicPropertySource
    static void accountServiceUrl(DynamicPropertyRegistry registry) {
        wireMockServer.start();
        registry.add("account-service.base-url", () -> "http://localhost:" + wireMockServer.port());
        // Tighten the breaker's minimum call count for a fast, deterministic test.
        registry.add("resilience4j.circuitbreaker.instances.accountService.minimumNumberOfCalls", () -> 5);
        registry.add("resilience4j.circuitbreaker.instances.accountService.slidingWindowSize", () -> 5);
        registry.add("resilience4j.circuitbreaker.instances.accountService.failureRateThreshold", () -> 50);
    }

    @Autowired
    private MockMvc mockMvc;

    @AfterEach
    void tearDown() {
        if (wireMockServer.isRunning()) {
            wireMockServer.stop();
        }
    }

    private String eventJson(String eventId, String accountId) {
        return """
            {"eventId":"%s","accountId":"%s","type":"CREDIT","amount":10.00,"currency":"USD","eventTimestamp":"2026-01-01T00:00:00Z"}
            """.formatted(eventId, accountId);
    }

    @Test
    void traceIdPropagatesFromGatewayToAccountServiceAndBackToClient() throws Exception {
        wireMockServer.stubFor(post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"eventId\":\"e\",\"accountId\":\"a\",\"resultingBalance\":10.00,\"duplicate\":false}")));

        String myTraceId = "trace-abc-123";

        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .header("X-Trace-Id", myTraceId)
                        .contentType("application/json")
                        .content(eventJson("evt-trace-1", "acct-trace-1")))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Trace-Id", myTraceId));

        // Assert the same trace id was forwarded to the Account Service call.
        wireMockServer.verify(postRequestedFor(urlMatching("/accounts/.*/transactions"))
                .withHeader("X-Trace-Id", equalTo(myTraceId)));
    }

    @Test
    void accountServiceDownReturns503ButEventIsStillRetrievable() throws Exception {
        wireMockServer.stubFor(post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));

        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .contentType("application/json")
                        .content(eventJson("evt-down-1", "acct-down-1")))
                .andExpect(status().isServiceUnavailable());

        // Even though the downstream apply failed, the event was persisted locally by the Gateway
        // and remains fully queryable (requirement #6: graceful degradation).
        mockMvc.perform(MockMvcRequestBuilders.get("/events/evt-down-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_DOWNSTREAM"));
    }

    @Test
    void repeatedFailuresOpenCircuitBreakerAndSubsequentCallsFailFastWithoutHittingAccountService() throws Exception {
        wireMockServer.stubFor(post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(500)));

        // Drive enough failing calls to open the breaker (minimumNumberOfCalls=5, 100% failure rate).
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(MockMvcRequestBuilders.post("/events")
                            .contentType("application/json")
                            .content(eventJson("evt-cb-" + i, "acct-cb-1")))
                    .andExpect(status().isServiceUnavailable());
        }

        int callsBeforeOpen = wireMockServer.getAllServeEvents().size();

        // This call should short-circuit: the breaker is open, so it must NOT reach WireMock at all.
        mockMvc.perform(MockMvcRequestBuilders.post("/events")
                        .contentType("application/json")
                        .content(eventJson("evt-cb-open-check", "acct-cb-1")))
                .andExpect(status().isServiceUnavailable());

        int callsAfterOpen = wireMockServer.getAllServeEvents().size();
        org.junit.jupiter.api.Assertions.assertEquals(callsBeforeOpen, callsAfterOpen,
                "Circuit breaker should be open: no additional call should have reached the Account Service");
    }

    @Test
    void readOnlyEndpointsStillWorkWhenAccountServiceIsCompletelyDown() throws Exception {
        // First, store an event successfully while Account Service is healthy.
        wireMockServer.stubFor(post(urlMatching("/accounts/.*/transactions"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"eventId\":\"e\",\"accountId\":\"a\",\"resultingBalance\":10.00,\"duplicate\":false}")));
        mockMvc.perform(MockMvcRequestBuilders.post("/events").contentType("application/json")
                        .content(eventJson("evt-ro-1", "acct-ro-1")))
                .andExpect(status().isCreated());

        // Now take the Account Service down entirely.
        wireMockServer.stop();

        // Local reads must still work - they never call the Account Service.
        mockMvc.perform(MockMvcRequestBuilders.get("/events/evt-ro-1")).andExpect(status().isOk());
        mockMvc.perform(MockMvcRequestBuilders.get("/events").param("account", "acct-ro-1")).andExpect(status().isOk());

        // Balance queries must fail clearly rather than hang or 500.
        mockMvc.perform(MockMvcRequestBuilders.get("/accounts/acct-ro-1/balance"))
                .andExpect(status().isServiceUnavailable());
    }
}
