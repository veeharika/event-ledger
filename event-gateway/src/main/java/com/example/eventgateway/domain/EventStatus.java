package com.example.eventgateway.domain;

public enum EventStatus {
    /** Persisted locally, downstream apply to Account Service still pending/unknown. */
    RECEIVED,
    /** Successfully applied to the Account Service. */
    APPLIED,
    /** Account Service was unreachable or its circuit breaker was open when we tried to apply this event. */
    PENDING_DOWNSTREAM
}
