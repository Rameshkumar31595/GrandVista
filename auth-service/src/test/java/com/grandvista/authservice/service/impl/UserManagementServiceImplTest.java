package com.grandvista.authservice.service.impl;

import com.grandvista.authservice.demo.DemoAccessGuard;
import com.grandvista.authservice.dto.UpdateUserRequest;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.exception.BusinessRuleException;
import com.grandvista.authservice.exception.DuplicateEmailException;
import com.grandvista.authservice.exception.ResourceNotFoundException;
import com.grandvista.authservice.repository.UserRepository;
import com.grandvista.authservice.client.BookingGate;
import com.grandvista.authservice.client.BookingGateUnavailableException;
import com.grandvista.authservice.verification.EmailVerificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.support.TransactionOperations;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserManagementServiceImplTest {

    private static final Long ADMIN_ID = 1L;
    private static final Long USER_ID = 2L;

    @Mock
    private UserRepository userRepository;
    @Mock
    private DemoAccessGuard demoAccessGuard;
    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private BookingGate bookingGate;
    @Mock
    private EmailVerificationRepository verificationRepository;

    private UserManagementServiceImpl service;

    @Mock
    private com.grandvista.authservice.verification.VerificationMailer mailer;

    @BeforeEach
    void setUp() {
        service = new UserManagementServiceImpl(userRepository, demoAccessGuard, passwordEncoder, bookingGate,
                verificationRepository, TransactionOperations.withoutTransaction(), mailer);
    }

    private User user(long id, String name, String email, Role role) {
        User u = new User(name, email, "hash", role);
        try {
            var f = User.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(u, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return u;
    }

    @Test
    void listUsersShowsUnfinishedDeletionsSoTheyCanBeCompleted() {
        User active = user(2L, "Asha", "asha@example.com", Role.ROLE_USER);
        User pending = user(3L, "Old", "old@example.com", Role.ROLE_USER);
        pending.softDelete();
        when(userRepository.findAll(Sort.by("id"))).thenReturn(List.of(active, pending));

        var result = service.listUsers();

        assertThat(result).extracting("email").containsExactly("asha@example.com", "old@example.com");
        assertThat(result.get(0).deletedAt()).isNull();
        assertThat(result.get(1).deletedAt()).isNotNull();
    }

    @Test
    void updateUserTrimsAndNormalizesNameAndEmail() {
        User target = user(USER_ID, "Old Name", "old@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(userRepository.existsByEmail("new@example.com")).thenReturn(false);

        var response = service.updateUser(USER_ID,
                new UpdateUserRequest("  New Name  ", "  New@Example.COM ", null), ADMIN_ID);

        assertThat(target.getName()).isEqualTo("New Name");
        assertThat(target.getEmail()).isEqualTo("new@example.com");
        assertThat(target.getPassword()).isEqualTo("hash");
        assertThat(response.email()).isEqualTo("new@example.com");
        verify(passwordEncoder, never()).encode(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void updateUserRehashesPasswordWhenProvided() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(passwordEncoder.encode("Newpass1")).thenReturn("$2a$10$newhash");

        service.updateUser(USER_ID, new UpdateUserRequest("Asha", "asha@example.com", "Newpass1"), ADMIN_ID);

        assertThat(target.getPassword()).isEqualTo("$2a$10$newhash");
    }

    @Test
    void updateUserRejectsDuplicateEmail() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(userRepository.existsByEmail("taken@example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.updateUser(USER_ID,
                new UpdateUserRequest("Asha", "taken@example.com", null), ADMIN_ID))
                .isInstanceOf(DuplicateEmailException.class);
    }

    @Test
    void updateUserRejectsReservedDemoDomain() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> service.updateUser(USER_ID,
                new UpdateUserRequest("Asha", "x@demo.grandvista.local", null), ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void updateUserRejectsDemoAccountTarget() {
        User demo = user(USER_ID, "Manager", "demo.manager@demo.grandvista.local", Role.ROLE_ADMIN);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(demo));

        assertThatThrownBy(() -> service.updateUser(USER_ID,
                new UpdateUserRequest("Renamed", "demo.manager@demo.grandvista.local", null), ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Demo accounts");
    }

    @Test
    void updateUserOnDeletedUserIsNotFound() {
        User deleted = user(USER_ID, "Gone", "gone@example.com", Role.ROLE_USER);
        deleted.softDelete();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(deleted));

        assertThatThrownBy(() -> service.updateUser(USER_ID,
                new UpdateUserRequest("Gone", "gone@example.com", null), ADMIN_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deleteUserRemovesTheRowAfterTheBookingGateClosed() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(true, 0));

        service.deleteUser(USER_ID, ADMIN_ID);

        InOrder order = org.mockito.Mockito.inOrder(userRepository, bookingGate, verificationRepository);
        order.verify(userRepository).saveAndFlush(target);            // marked first: login/account check refuse it
        order.verify(bookingGate).closeIfNoOpenBookings(USER_ID);       // then the booking gate
        order.verify(verificationRepository).deleteByEmail("asha@example.com");
        order.verify(userRepository).delete(target);                    // row removed last
        assertThat(target.isDeleted()).isTrue();
        verify(userRepository, never()).clearDeletedAt(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void deleteUserIsRefusedAndRestoredWhenTheUserHasOpenBookings() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(false, 2));
        when(userRepository.clearDeletedAt(org.mockito.ArgumentMatchers.eq(USER_ID),
                org.mockito.ArgumentMatchers.any())).thenReturn(1);

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("2 active or upcoming booking");

        verify(userRepository).clearDeletedAt(USER_ID, target.getDeletedAt());
        verify(userRepository, never()).delete(org.mockito.ArgumentMatchers.any(User.class));
        verify(verificationRepository, never()).deleteByEmail(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void deleteUserStaysPendingAndLockedWhenTheBookingServiceCannotBeAsked() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenThrow(new BookingGateUnavailableException("down", null));

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(BookingGateUnavailableException.class);

        // Outcome of the gate call is unknown: never undo (a closed gate may exist), never delete.
        assertThat(target.isDeleted()).isTrue();
        verify(userRepository, never()).clearDeletedAt(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any());
        verify(userRepository, never()).delete(org.mockito.ArgumentMatchers.any(User.class));
    }

    @Test
    void deleteUserCanBeRepeatedToFinishAnUnfinishedDeletion() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        target.softDelete();
        var marker = target.getDeletedAt();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(true, 0));

        service.deleteUser(USER_ID, ADMIN_ID);

        assertThat(target.getDeletedAt()).isEqualTo(marker);   // marker not re-stamped
        verify(userRepository).delete(target);
    }

    @Test
    void deletionSendsTheNoticeOnceAfterTheRowIsGone() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(true, 0));

        assertThat(service.deleteUser(USER_ID, ADMIN_ID)).isTrue();

        InOrder order = org.mockito.Mockito.inOrder(userRepository, mailer);
        order.verify(userRepository).delete(target);
        order.verify(mailer).sendAccountDeleted("asha@example.com");
        org.mockito.Mockito.verifyNoMoreInteractions(mailer);
    }

    @Test
    void mailFailureNeverUndoesTheDeletionAndIsReported() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(true, 0));
        org.mockito.Mockito.doThrow(new IllegalStateException("mail down")).when(mailer).sendAccountDeleted(any());

        assertThat(service.deleteUser(USER_ID, ADMIN_ID)).isFalse();
        verify(userRepository).delete(target);
    }

    @Test
    void noNoticeWhenDeletionIsRefusedOrStillPending() {
        User target = user(USER_ID, "Asha", "asha@example.com", Role.ROLE_USER);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(target));
        when(bookingGate.closeIfNoOpenBookings(USER_ID)).thenReturn(new BookingGate.GateResult(false, 1));
        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID)).isInstanceOf(BusinessRuleException.class);
        org.mockito.Mockito.verifyNoInteractions(mailer);
    }

    @Test
    void deleteUserRefusesSelfDelete() {
        assertThatThrownBy(() -> service.deleteUser(ADMIN_ID, ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("own account");
        verify(bookingGate, never()).closeIfNoOpenBookings(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void deleteUserRefusesAdministratorAccounts() {
        User admin = user(USER_ID, "Other Admin", "other@example.com", Role.ROLE_ADMIN);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(admin));

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Administrator accounts cannot be deleted");

        assertThat(admin.isDeleted()).isFalse();
        verify(bookingGate, never()).closeIfNoOpenBookings(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void deleteUserRefusesDemoAccountTarget() {
        User demo = user(USER_ID, "Manager", "demo.manager@demo.grandvista.local", Role.ROLE_ADMIN);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(demo));

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Demo accounts");
        assertThat(demo.isDeleted()).isFalse();
    }

    @Test
    void demoAdminCannotDeleteAdministrator() {
        User targetAdmin = user(USER_ID, "Real Admin", "real@example.com", Role.ROLE_ADMIN);
        User demoActor = user(ADMIN_ID, "Demo Manager", "demo.manager@demo.grandvista.local", Role.ROLE_ADMIN);
        when(demoAccessGuard.restrictDemoAdmin()).thenReturn(true);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(targetAdmin));
        when(userRepository.findById(ADMIN_ID)).thenReturn(Optional.of(demoActor));

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void deleteUserOnMissingUserIsNotFound() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteUser(USER_ID, ADMIN_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
