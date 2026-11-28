package com.grandvista.authservice.dto;

import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;

import java.time.Instant;

/**
 * Public view of a user account - never contains the password hash.
 * {@code deletedAt} is only set for an account whose deletion started but was not completed (it can be finished
 * from the admin list).
 */
public record UserResponse(
        Long id,
        String name,
        String email,
        Role role,
        Instant createdAt,
        Instant deletedAt
) {

    public UserResponse(Long id, String name, String email, Role role, Instant createdAt) {
        this(id, name, email, role, createdAt, null);
    }

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getName(), user.getEmail(), user.getRole(), user.getCreatedAt(),
                user.getDeletedAt());
    }
}
