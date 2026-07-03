package com.example.eventgateway.service;

import com.example.eventgateway.client.AccountServiceClient;
import com.example.eventgateway.domain.EventRecord;
import com.example.eventgateway.domain.EventStatus;
import com.example.eventgateway.dto.*;
import com.example.eventgateway.exception.AccountServiceUnavailableException;
import com.example.eventgateway.exception.EventNotFoundException;
import com.example.eventgateway.repository.EventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import java.math.BigDecimal;
import java.util.List;

@Service
public class EventService {

    private static final Logger log = LoggerFactory.getLogger(EventService.class);

    private final EventRepository repository;
    private final AccountServiceClient accountServiceClient;
    private final ObjectMapper objectMapper;
    private final Counter eventsReceivedCounter;
    private final Counter eventsDuplicateCounter;
    private final Counter eventsAppliedCounter;
    private final Counter eventsDownstreamUnavailableCounter;

    public EventService(EventRepository repository,
                         AccountServiceClient accountServiceClient,
                         ObjectMapper objectMapper,
                         MeterRegistry meterRegistry) {
        this.repository = repository;
        this.accountServiceClient = accountServiceClient;
        this.objectMapper = objectMapper;
        this.eventsReceivedCounter = Counter.builder("event_gateway.events.received")
                .register(meterRegistry);
        this.eventsDuplicateCounter = Counter.builder("event_gateway.events.duplicate")
                .register(meterRegistry);
        this.eventsAppliedCounter = Counter.builder("event_gateway.events.applied")
                .register(meterRegistry);
        this.eventsDownstreamUnavailableCounter = Counter.builder("event_gateway.events.downstream_unavailable")
                .register(meterRegistry);
    }

    /**
     * Handles a new event submission end to end:
     *  1. Idempotency check by eventId - if seen before, return the original, no side effects.
     *  2. Persist the event locally (this always succeeds independently of the Account Service).
     *  3. Attempt to apply it to the Account Service. If that fails/is unavailable, the event
     *     stays recorded locally as PENDING_DOWNSTREAM and we surface a 503 to the caller -
     *     but the event itself is not lost and remains queryable.
     */
    public EventOutcome submitEvent(EventRequest request) {
        eventsReceivedCounter.increment();

        var existing = repository.findByEventId(request.getEventId());
        if (existing.isPresent()) {
            log.info("Duplicate event submission eventId={}", request.getEventId());
            eventsDuplicateCounter.increment();
            return new EventOutcome(EventResponse.from(existing.get(), objectMapper, true), false);
        }

        String metadataJson = serializeMetadata(request);
        EventRecord record = new EventRecord(
                request.getEventId(),
                request.getAccountId(),
                request.getType(),
                request.getAmount(),
                request.getCurrency(),
                request.getEventTimestamp(),
                metadataJson,
                EventStatus.RECEIVED
        );
        repository.save(record);
        log.info("Received and stored event eventId={} accountId={}", request.getEventId(), request.getAccountId());

        try {
            AccountTransactionRequest txnRequest = new AccountTransactionRequest(
                    request.getEventId(), request.getType(), request.getAmount(),
                    request.getCurrency(), request.getEventTimestamp());
            accountServiceClient.applyTransaction(request.getAccountId(), txnRequest);

            record.setStatus(EventStatus.APPLIED);
            repository.save(record);
            eventsAppliedCounter.increment();
            log.info("Applied event to Account Service eventId={}", request.getEventId());
            return new EventOutcome(EventResponse.from(record, objectMapper, false), true);
        }  catch (AccountServiceUnavailableException e) {
            // Event is already durably stored locally; only the downstream apply failed.
            record.setStatus(EventStatus.PENDING_DOWNSTREAM);
            repository.save(record);
            eventsDownstreamUnavailableCounter.increment();
            log.warn("Event stored but Account Service unavailable, eventId={}: {}",
                    request.getEventId(), e.getMessage());
            throw e;
        }
    }

    public EventResponse getEvent(String eventId) {
        EventRecord record = repository.findByEventId(eventId)
                .orElseThrow(() -> new EventNotFoundException(eventId));
        return EventResponse.from(record, objectMapper, false);
    }

    public List<EventResponse> getEventsForAccount(String accountId) {
        return repository.findByAccountIdOrderByEventTimestampAsc(accountId).stream()
                .map(r -> EventResponse.from(r, objectMapper, false))
                .toList();
    }

    public BigDecimal getBalance(String accountId) {
        return accountServiceClient.getBalance(accountId);
    }

    private String serializeMetadata(EventRequest request) {
        if (request.getMetadata() == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(request.getMetadata());
        } catch (Exception e) {
            log.warn("Failed to serialize metadata for eventId={}, storing as null", request.getEventId());
            return null;
        }
    }

    /** Wraps the response plus whether the downstream apply succeeded, for controller status-code decisions. */
    public record EventOutcome(EventResponse response, boolean appliedDownstream) {}
}
