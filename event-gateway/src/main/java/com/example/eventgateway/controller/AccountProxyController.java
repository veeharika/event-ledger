package com.example.eventgateway.controller;

import com.example.eventgateway.service.EventService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Not in the original endpoint table, but requirement #6 (Graceful Degradation) explicitly calls
 * out "Balance queries" as something the Gateway must handle - returning a clear error when the
 * Account Service is unreachable. This thin passthrough exists so that requirement is testable
 * through the public-facing Gateway rather than only against the internal Account Service.
 */
@RestController
@RequestMapping("/accounts")
public class AccountProxyController {

    private final EventService eventService;

    public AccountProxyController(EventService eventService) {
        this.eventService = eventService;
    }

    @GetMapping("/{accountId}/balance")
    public ResponseEntity<Map<String, Object>> getBalance(@PathVariable String accountId) {
        BigDecimal balance = eventService.getBalance(accountId);
        return ResponseEntity.ok(Map.of("accountId", accountId, "balance", balance));
    }
}
