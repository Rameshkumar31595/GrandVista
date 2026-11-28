package com.grandvista.authservice.service.impl;

import com.grandvista.authservice.client.BookingGate;
import com.grandvista.authservice.demo.DemoAccessGuard;
import com.grandvista.authservice.verification.EmailVerificationRepository;
import org.springframework.transaction.support.TransactionOperations;
import java.time.Instant;
import com.grandvista.authservice.demo.DemoAccount;
import com.grandvista.authservice.dto.UpdateRoleRequest;
import com.grandvista.authservice.dto.UpdateUserRequest;
import com.grandvista.authservice.exception.DuplicateEmailException;
import com.grandvista.authservice.dto.UserResponse;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.exception.BusinessRuleException;
import com.grandvista.authservice.exception.ResourceNotFoundException;
import com.grandvista.authservice.repository.UserRepository;
import com.grandvista.authservice.service.UserManagementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class UserManagementServiceImpl implements UserManagementService {

    private static final Logger log = LoggerFactory.getLogger(UserManagementServiceImpl.class);

    private final UserRepository userRepository;
    private final DemoAccessGuard demoAccessGuard;
    private final PasswordEncoder passwordEncoder;
    private final BookingGate bookingGate;
    private final EmailVerificationRepository verificationRepository;
    private final TransactionOperations tx;
    private final com.grandvista.authservice.verification.VerificationMailer mailer;

    public UserManagementServiceImpl(UserRepository userRepository, DemoAccessGuard demoAccessGuard,
                                     PasswordEncoder passwordEncoder, BookingGate bookingGate,
                                     EmailVerificationRepository verificationRepository, TransactionOperations tx,
                                     com.grandvista.authservice.verification.VerificationMailer mailer) {
        this.userRepository = userRepository;
        this.demoAccessGuard = demoAccessGuard;
        this.passwordEncoder = passwordEncoder;
        this.bookingGate = bookingGate;
        this.verificationRepository = verificationRepository;
        this.tx = tx;
        this.mailer = mailer;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> listUsers() {
        // Includes accounts whose deletion was started but not finished, so an administrator can complete it.
        return userRepository.findAll(Sort.by("id")).stream().map(UserResponse::from).toList();
    }

    @Override
    @Transactional
    public UserResponse changeRole(Long targetUserId, UpdateRoleRequest request, Long actingAdminId) {
        if (targetUserId.equals(actingAdminId)) {
            // Prevents an administrator from accidentally locking themselves out.
            throw new BusinessRuleException("Administrators cannot change their own role");
        }
        User user = findActiveUser(targetUserId);
        if (demoAccessGuard.restrictDemoAdmin() && actingAsDemoAccount(actingAdminId)
                && (request.role() == Role.ROLE_ADMIN || user.getRole() == Role.ROLE_ADMIN)) {
            // Public deployment: whoever holds the shared demo administrator must not be able to mint or remove admins.
            log.warn("Demo administrator id={} tried to change administrator rights of user id={} - refused",
                    actingAdminId, targetUserId);
            throw new AccessDeniedException("Demo administrator cannot change administrator rights");
        }
        user.setRole(request.role());
        log.info("Admin id={} changed role of user id={} to {}", actingAdminId, targetUserId, request.role());
        return UserResponse.from(user);
    }

    @Override
    @Transactional
    public UserResponse updateUser(Long targetUserId, UpdateUserRequest request, Long actingAdminId) {
        User user = findActiveUser(targetUserId);
        rejectReservedAccount(user, "modified");
        rejectDemoAdminTouchingAdmin(user, actingAdminId, "modify");
        String email = request.email().trim().toLowerCase();
        if (!email.equals(user.getEmail())) {
            if (DemoAccount.isReservedEmail(email)) {
                throw new BusinessRuleException("This e-mail domain is reserved");
            }
            if (userRepository.existsByEmail(email)) {
                throw new DuplicateEmailException(email);
            }
        }
        user.setName(request.name().trim());
        user.setEmail(email);
        if (request.password() != null) {
            user.setPassword(passwordEncoder.encode(request.password()));
            userRepository.bumpSessionVersion(user.getId()); // signs out the user's existing sessions
        }
        log.info("Admin id={} updated profile of user id={}", actingAdminId, targetUserId);
        return UserResponse.from(user);
    }

    /**
     * Permanently deletes a regular user's account (the row is removed from the auth database).
     * <ol>
     *   <li>Validate and mark the account as being deleted (committed): login and the other services' account check
     *       refuse it from now on.</li>
     *   <li>Ask the Booking Service to close the user's booking gate. It refuses ("blocked") while the user has an
     *       open booking, otherwise it makes new bookings impossible for good. The call is idempotent.</li>
     *   <li>Blocked: undo the marker (compare-and-set) and tell the admin. Gate closed: remove the row and the
     *       e-mail's pending verification rows.</li>
     * </ol>
     * If the Booking Service cannot be asked or the final removal fails, the marker stays: the account remains
     * locked and visible as "deletion pending", and calling delete again finishes the job.
     */
    @Override
    public boolean deleteUser(Long targetUserId, Long actingAdminId) {
        if (targetUserId.equals(actingAdminId)) {
            // Prevents an administrator from accidentally locking themselves out.
            throw new BusinessRuleException("Administrators cannot delete their own account");
        }
        Instant marker = tx.execute(status -> {
            User user = userRepository.findById(targetUserId)
                    .orElseThrow(() -> new ResourceNotFoundException("User " + targetUserId + " not found"));
            rejectReservedAccount(user, "deleted");
            rejectDemoAdminTouchingAdmin(user, actingAdminId, "delete");
            if (user.getRole() == Role.ROLE_ADMIN) {
                throw new BusinessRuleException(
                        "Administrator accounts cannot be deleted here. Change the role to user first.");
            }
            if (!user.isDeleted()) {
                user.softDelete();
                userRepository.saveAndFlush(user);
                log.info("Admin id={} started deleting user id={}", actingAdminId, targetUserId);
            } else {
                log.info("Admin id={} resumes deleting user id={}", actingAdminId, targetUserId);
            }
            return user.getDeletedAt();
        });

        BookingGate.GateResult gate = bookingGate.closeIfNoOpenBookings(targetUserId);
        if (!gate.closed()) {
            int restored = tx.execute(status -> userRepository.clearDeletedAt(targetUserId, marker));
            log.info("Admin id={} delete of user id={} refused: {} open booking(s); restored={}", actingAdminId,
                    targetUserId, gate.openBookings(), restored);
            throw new BusinessRuleException("This user has " + gate.openBookings()
                    + " active or upcoming booking(s). Cancel them or wait until the stays are over before deleting.");
        }

        String deletedEmail = tx.execute(status -> {
            User user = userRepository.findById(targetUserId).orElse(null);
            if (user == null) {
                return null;
            }
            String email = user.getEmail();
            verificationRepository.deleteByEmail(email);
            userRepository.delete(user);
            return email;
        });
        log.info("Admin id={} deleted user id={} permanently", actingAdminId, targetUserId);
        // The deletion is final and nothing about the person is kept, so the notice is sent once and never retried.
        // Only the call that removed the row sends it, so a repeated request cannot mail the address twice.
        if (deletedEmail == null) {
            return false;
        }
        try {
            mailer.sendAccountDeleted(deletedEmail);
            return true;
        } catch (RuntimeException ex) {
            log.warn("Account-deleted notice for user id={} could not be sent ({})", targetUserId,
                    ex.getClass().getSimpleName());
            return false;
        }
    }

    private User findActiveUser(Long targetUserId) {
        User user = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User " + targetUserId + " not found"));
        if (user.isDeleted()) {
            throw new ResourceNotFoundException("User " + targetUserId + " not found");
        }
        return user;
    }

    private void rejectReservedAccount(User user, String action) {
        if (DemoAccount.isReservedEmail(user.getEmail())) {
            throw new BusinessRuleException("Demo accounts cannot be " + action);
        }
    }

    private void rejectDemoAdminTouchingAdmin(User target, Long actingAdminId, String action) {
        if (demoAccessGuard.restrictDemoAdmin() && actingAsDemoAccount(actingAdminId)
                && target.getRole() == Role.ROLE_ADMIN) {
            log.warn("Demo administrator id={} tried to {} administrator id={} - refused",
                    actingAdminId, action, target.getId());
            throw new AccessDeniedException("Demo administrator cannot " + action + " administrator accounts");
        }
    }

    private boolean actingAsDemoAccount(Long actingAdminId) {
        return userRepository.findById(actingAdminId).map(actor -> DemoAccount.isReservedEmail(actor.getEmail()))
                .orElse(true);
    }
}
