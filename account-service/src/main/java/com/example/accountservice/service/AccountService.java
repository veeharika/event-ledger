package com.example.accountservice.service;

import com.example.accountservice.domain.TransactionRecord;
import com.example.accountservice.domain.TransactionType;
import com.example.accountservice.dto.*;
import com.example.accountservice.exception.AccountNotFoundException;
import com.example.accountservice.repository.TransactionRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final TransactionRepository repository;
    private final Counter transactionsAppliedCounter;
    private final Counter transactionsDuplicateCounter;

    public AccountService(TransactionRepository repository, MeterRegistry meterRegistry) {
        this.repository = repository;
        this.transactionsAppliedCounter = Counter.builder("account_service.transactions.applied")
                .description("Number of transactions successfully applied to an account")
                .register(meterRegistry);
        this.transactionsDuplicateCounter = Counter.builder("account_service.transactions.duplicate")
                .description("Number of transaction submissions rejected as duplicates")
                .register(meterRegistry);
    }

    /**
     * Applies a transaction to an account. Idempotent on eventId: if the same
     * eventId has already been applied, this is a no-op and returns the original result.
     */
    public TransactionResponse applyTransaction(String accountId, TransactionRequest request) {
        var existing = repository.findByEventId(request.getEventId());
        if (existing.isPresent()) {
            log.info("Duplicate transaction eventId={} accountId={} - ignoring re-apply", request.getEventId(), accountId);
            transactionsDuplicateCounter.increment();
            BigDecimal balance = computeBalance(accountId);
            return TransactionResponse.from(existing.get(), balance, true);
        }

        TransactionRecord record = new TransactionRecord(
                request.getEventId(),
                accountId,
                request.getType(),
                request.getAmount(),
                request.getCurrency(),
                request.getEventTimestamp()
        );
        repository.save(record);
        transactionsAppliedCounter.increment();
        BigDecimal balance = computeBalance(accountId);
        log.info("Applied transaction eventId={} accountId={} type={} amount={} newBalance={}",
                request.getEventId(), accountId, request.getType(), request.getAmount(), balance);
        return TransactionResponse.from(record, balance, false);
    }

    public BalanceResponse getBalance(String accountId) {
        List<TransactionRecord> transactions = repository.findByAccountId(accountId);
        if (transactions.isEmpty()) {
            throw new AccountNotFoundException(accountId);
        }
        String currency = transactions.get(0).getCurrency();
        return new BalanceResponse(accountId, computeBalance(accountId), currency);
    }

    public AccountDetailResponse getAccountDetail(String accountId) {
        List<TransactionRecord> transactions = repository.findByAccountIdOrderByEventTimestampDesc(accountId);
        if (transactions.isEmpty()) {
            throw new AccountNotFoundException(accountId);
        }
        BigDecimal balance = computeBalance(accountId);
        List<TransactionResponse> recent = transactions.stream()
                .sorted(Comparator.comparing(TransactionRecord::getEventTimestamp).reversed())
                .limit(20)
                .map(t -> TransactionResponse.from(t, balance, false))
                .toList();
        return new AccountDetailResponse(accountId, balance, recent);
    }

    private BigDecimal computeBalance(String accountId) {
        return repository.findByAccountId(accountId).stream()
                .map(t -> t.getType() == TransactionType.CREDIT ? t.getAmount() : t.getAmount().negate())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
