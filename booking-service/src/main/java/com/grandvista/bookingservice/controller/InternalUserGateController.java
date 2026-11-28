package com.grandvista.bookingservice.controller;

import com.grandvista.bookingservice.service.UserDeletionGateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service API for the Auth Service (X-Internal-Api-Key). Never routed by the API Gateway. */
@RestController
@RequestMapping("/internal/users")
@Tag(name = "Internal - user deletion gate (Auth Service only)")
public class InternalUserGateController {

    public record GateResponse(String status, long openBookings) { }

    private final UserDeletionGateService gateService;

    public InternalUserGateController(UserDeletionGateService gateService) {
        this.gateService = gateService;
    }

    @PostMapping("/{userId}/deletion-gate/close")
    @Operation(summary = "Close the booking gate for a user being deleted, unless the user has open bookings. "
            + "Idempotent: CLOSED can be asked for again, BLOCKED leaves everything unchanged.")
    public GateResponse close(@PathVariable Long userId) {
        UserDeletionGateService.Result result = gateService.closeIfNoOpenBookings(userId);
        return new GateResponse(result.outcome().name(), result.openBookings());
    }
}
