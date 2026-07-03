package com.example.eventgateway.exception;

/** Thrown when the Account Service cannot be reached, times out, or the circuit breaker is open. */
public class AccountServiceUnavailableException extends RuntimeException {
    public AccountServiceUnavailableException(String message) {
        super(message);
    }

    public AccountServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
