package com.grandvista.authservice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(name = "users", uniqueConstraints = @UniqueConstraint(name = "uk_users_email", columnNames = "email"))
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 150)
    private String email;

    /** BCrypt hash - the plain password is never stored. */
    @Column(name = "password_hash", nullable = false, length = 100)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Deletion-in-progress marker. An administrator's delete first sets it (login and the account check refuse the
     * user at once), then asks the Booking Service to close the user's gate, then removes the row for good.
     * A row that still carries the marker is a delete that was started and not finished; it stays in the admin
     * list so the delete can be completed.
     */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /**
     * Counts password changes (reset by e-mail, admin change). Every token carries the value it was issued under
     * (claim "sv"); a token whose value differs from the account's current one is refused everywhere.
     * Null (rows created before this column existed) means 0.
     * Never written by entity updates ({@code updatable = false}): the only writer is the atomic
     * {@code UserRepository#bumpSessionVersion}, so two concurrent password changes cannot lose an increment.
     */
    @Column(name = "session_version", updatable = false)
    private Integer sessionVersion;

    protected User() {
        // required by JPA
    }

    public User(String name, String email, String password, Role role) {
        this.name = name;
        this.email = email;
        this.password = password;
        this.role = role;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getEmail() {
        return email;
    }

    public String getPassword() {
        return password;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    /**
     * Changes the password only. Whoever changes a password must also call
     * {@code UserRepository#bumpSessionVersion(id)} in the same transaction to sign out the existing sessions.
     */
    public void setPassword(String password) {
        this.password = password;
    }

    public int currentSessionVersion() {
        return sessionVersion == null ? 0 : sessionVersion;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    public void softDelete() {
        // Microseconds: exactly what the database stores, so the compare-and-set in clearDeletedAt matches.
        this.deletedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    /** Undo {@link #softDelete()}; only used when a delete is refused after it was started. */
    public void restore() {
        this.deletedAt = null;
    }

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
