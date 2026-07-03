package com.example.eventgateway.controller;

import com.example.eventgateway.dto.EventRequest;
import com.example.eventgateway.dto.EventResponse;
import com.example.eventgateway.service.EventService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/events")
public class EventController {

    private final EventService eventService;

    public EventController(EventService eventService) {
        this.eventService = eventService;
    }

    @PostMapping
    public ResponseEntity<EventResponse> submitEvent(@Valid @RequestBody EventRequest request) {
        var outcome = eventService.submitEvent(request);
        // If this eventId already existed, return 200 with the original record (idempotent no-op).
        if (outcome.response().isDuplicate()) {
            return ResponseEntity.ok(outcome.response());
        }
        // A brand-new event that was successfully applied downstream -> 201 Created.
        return ResponseEntity.status(HttpStatus.CREATED).body(outcome.response());
    }

    @GetMapping("/{id}")
    public ResponseEntity<EventResponse> getEvent(@PathVariable String id) {
        return ResponseEntity.ok(eventService.getEvent(id));
    }

    @GetMapping
    public ResponseEntity<List<EventResponse>> listEvents(@RequestParam String account) {
        return ResponseEntity.ok(eventService.getEventsForAccount(account));
    }
}
