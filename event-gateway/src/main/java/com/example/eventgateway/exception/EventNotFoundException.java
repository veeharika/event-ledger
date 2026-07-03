package com.example.eventgateway.exception;

public class EventNotFoundException extends RuntimeException {
    public EventNotFoundException(String eventId) {
        super("No event found with id " + eventId);
    }
}
