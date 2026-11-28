package com.grandvista.authservice.repository;

import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    boolean existsByRole(Role role);

    /** Active (not soft-deleted) administrators, for the last-admin guard on delete. */
    long countByRoleAndDeletedAtIsNull(Role role);

    /** Admin list: soft-deleted accounts are hidden. */
    java.util.List<User> findAllByDeletedAtIsNull(org.springframework.data.domain.Sort sort);

    /** Undo a started delete only if nobody changed the marker since (compare-and-set on the timestamp). */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query(
            "update User u set u.deletedAt = null where u.id = :id and u.deletedAt = :marker")
    int clearDeletedAt(@org.springframework.data.repository.query.Param("id") Long id,
                       @org.springframework.data.repository.query.Param("marker") java.time.Instant marker);

    /**
     * Signs out every existing session of the user: one atomic increment inside the database (no read-modify-write),
     * so concurrent password changes each count. Call in the same transaction as the password change.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @org.springframework.data.jpa.repository.Query(
            "update User u set u.sessionVersion = coalesce(u.sessionVersion, 0) + 1 where u.id = :id")
    int bumpSessionVersion(@org.springframework.data.repository.query.Param("id") Long id);
}
