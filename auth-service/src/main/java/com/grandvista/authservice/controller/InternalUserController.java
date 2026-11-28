package com.grandvista.authservice.controller;

import com.grandvista.authservice.dto.AccountStatus;
import com.grandvista.authservice.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service API (X-Internal-Api-Key). Never routed by the API Gateway. */
@RestController
@RequestMapping("/internal/users")
@Tag(name = "Internal - account status (other services only)")
public class InternalUserController {

    private final UserRepository userRepository;

    public InternalUserController(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @GetMapping("/{userId}/status")
    @Transactional(readOnly = true)
    @Operation(summary = "Does the account still exist, is it being deleted, and which role does it have now")
    public AccountStatus status(@PathVariable Long userId) {
        return userRepository.findById(userId)
                .map(user -> new AccountStatus(true, user.isDeleted(), user.getRole().name(),
                        user.currentSessionVersion()))
                .orElseGet(() -> new AccountStatus(false, false, null, null));
    }
}
