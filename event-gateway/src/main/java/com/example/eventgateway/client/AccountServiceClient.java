package com.example.eventgateway.client;

import com.example.eventgateway.dto.AccountTransactionRequest;
import com.example.eventgateway.dto.AccountTransactionResult;
import com.example.eventgateway.exception.AccountServiceUnavailableException;
import com.example.eventgateway.web.TraceIdFilter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.function.Supplier;

/**
 * Thin client for the internal Account Service, wrapped in a Resilience4j circuit breaker.
 *
 * Why a circuit breaker (over pure retry or a bulkhead) for this call:
 *  - The Gateway->AccountService call is synchronous and on the client's critical path, so once
 *    the Account Service is clearly down, we want to fail fast instead of piling up slow/timed-out
 *    calls against it (which would also slow down unrelated Gateway requests).
 *  - A circuit breaker gives the Account Service breathing room to recover instead of being
 *    hammered by a constant stream of retries from every Gateway request.
 *  - It's also the easiest pattern to demonstrate/verify in a test: force failures, watch the
 *    breaker open, and watch requests short-circuit to a 503 instead of hanging.
 */
@Component
public class AccountServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AccountServiceClient.class);
    private static final String CIRCUIT_BREAKER_NAME = "accountService";

    private final RestTemplate restTemplate;
    private final CircuitBreaker circuitBreaker;
    private final String baseUrl;

    public AccountServiceClient(RestTemplate accountServiceRestTemplate,
                                 CircuitBreakerRegistry circuitBreakerRegistry,
                                 @Value("${account-service.base-url}") String baseUrl) {
        this.restTemplate = accountServiceRestTemplate;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER_NAME);
        this.baseUrl = baseUrl;
    }

    public AccountTransactionResult applyTransaction(String accountId, AccountTransactionRequest request) {
        return callWithCircuitBreaker(() -> {
            HttpEntity<AccountTransactionRequest> entity = new HttpEntity<>(request, jsonHeadersWithTrace());
            ResponseEntity<AccountTransactionResult> response = restTemplate.exchange(
                    baseUrl + "/accounts/" + accountId + "/transactions",
                    HttpMethod.POST,
                    entity,
                    AccountTransactionResult.class
            );
            return response.getBody();
        }, "apply transaction for account " + accountId);
    }

    public BigDecimal getBalance(String accountId) {
        return callWithCircuitBreaker(() -> {
            HttpEntity<Void> entity = new HttpEntity<>(jsonHeadersWithTrace());
            ResponseEntity<BalanceDto> response = restTemplate.exchange(
                    baseUrl + "/accounts/" + accountId + "/balance",
                    HttpMethod.GET,
                    entity,
                    BalanceDto.class
            );
            return response.getBody() == null ? null : response.getBody().balance;
        }, "get balance for account " + accountId);
    }

    private <T> T callWithCircuitBreaker(Supplier<T> call, String description) {
        Supplier<T> decorated = CircuitBreaker.decorateSupplier(circuitBreaker, call);
        try {
            return decorated.get();
        } catch (CallNotPermittedException e) {
            log.warn("Circuit breaker OPEN - short-circuiting call to Account Service ({})", description);
            throw new AccountServiceUnavailableException(
                    "Account Service is currently unavailable (circuit breaker open): " + description, e);
        } catch (ResourceAccessException e) {
            // covers connect timeout, read timeout, connection refused
            log.warn("Account Service unreachable/timed out ({}): {}", description, e.getMessage());
            throw new AccountServiceUnavailableException(
                    "Account Service is unreachable: " + description, e);
        } catch (RestClientException e) {
            log.warn("Account Service call failed ({}): {}", description, e.getMessage());
            throw new AccountServiceUnavailableException(
                    "Account Service call failed: " + description, e);
        }
    }

    private HttpHeaders jsonHeadersWithTrace() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        if (traceId != null) {
            headers.set(TraceIdFilter.TRACE_ID_HEADER, traceId);
        }
        return headers;
    }

    /** Minimal shape for deserializing Account Service's balance response. */
    static class BalanceDto {
        public String accountId;
        public BigDecimal balance;
        public String currency;
    }
}
