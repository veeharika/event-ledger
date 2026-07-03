package com.example.accountservice.repository;

import com.example.accountservice.domain.TransactionRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface TransactionRepository extends JpaRepository<TransactionRecord, Long> {

    Optional<TransactionRecord> findByEventId(String eventId);

    List<TransactionRecord> findByAccountIdOrderByEventTimestampDesc(String accountId);

    List<TransactionRecord> findByAccountId(String accountId);
}
