package com.example.accountservice;

import com.example.accountservice.domain.TransactionType;
import com.example.accountservice.dto.TransactionRequest;
import com.example.accountservice.exception.AccountNotFoundException;
import com.example.accountservice.service.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AccountServiceTests {

    @Autowired
    private AccountService accountService;

    private TransactionRequest request(String eventId, TransactionType type, String amount, String isoTimestamp) {
        TransactionRequest r = new TransactionRequest();
        r.setEventId(eventId);
        r.setType(type);
        r.setAmount(new BigDecimal(amount));
        r.setCurrency("USD");
        r.setEventTimestamp(Instant.parse(isoTimestamp));
        return r;
    }

    @Test
    void appliesCreditAndDebitCorrectly() {
        accountService.applyTransaction("acct-1", request("e1", TransactionType.CREDIT, "100.00", "2026-01-01T00:00:00Z"));
        accountService.applyTransaction("acct-1", request("e2", TransactionType.DEBIT, "30.00", "2026-01-02T00:00:00Z"));

        var balance = accountService.getBalance("acct-1");
        assertThat(balance.getBalance()).isEqualByComparingTo("70.00");
    }

    @Test
    void duplicateEventIdDoesNotChangeBalance() {
        var req = request("acct2-e1", TransactionType.CREDIT, "50.00", "2026-01-01T00:00:00Z");
        accountService.applyTransaction("acct-2", req);
        var second = accountService.applyTransaction("acct-2", req);

        assertThat(second.isDuplicate()).isTrue();
        assertThat(accountService.getBalance("acct-2").getBalance()).isEqualByComparingTo("50.00");
    }

    @Test
    void outOfOrderArrivalStillProducesCorrectBalance() {
        // later event arrives first
        accountService.applyTransaction("acct-3", request("acct3-e2", TransactionType.DEBIT, "20.00", "2026-01-05T00:00:00Z"));
        accountService.applyTransaction("acct-3", request("acct3-e1", TransactionType.CREDIT, "100.00", "2026-01-01T00:00:00Z"));

        assertThat(accountService.getBalance("acct-3").getBalance()).isEqualByComparingTo("80.00");
    }

    @Test
    void unknownAccountThrowsNotFound() {
        assertThatThrownBy(() -> accountService.getBalance("does-not-exist"))
                .isInstanceOf(AccountNotFoundException.class);
    }
}
