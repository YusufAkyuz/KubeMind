package com.kubemind.auth;

import com.kubemind.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountServiceTest {

    private static final String CURRENT = "current-pass";
    private static final String NEW = "a-better-pass";

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final User bob = new User("bob", encoder.encode(CURRENT), "USER");
    private UserRepository users;
    private AuditService audit;
    private AccountService service;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        audit = mock(AuditService.class);
        service = new AccountService(users, encoder, audit, "admin", "configured-pass");
        when(users.findByUsername("bob")).thenReturn(Optional.of(bob));
    }

    private void assertRefused(String username, String current, String next, HttpStatus status, String message) {
        assertThatThrownBy(() -> service.changePassword(username, current, next))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode()).isEqualTo(status);
                assertThat(e.getReason()).contains(message);
            });
        verify(users, never()).save(any());
        verify(audit).record(eq(username), isNull(), eq("CHANGE_OWN_PASSWORD"), eq("User/" + username),
            isNull(), eq(false), contains(message));
    }

    @Test
    void changesThePasswordAndAuditsItWithoutIt() {
        service.changePassword("bob", CURRENT, NEW);

        assertThat(encoder.matches(NEW, bob.getPasswordHash())).isTrue();
        verify(users).save(bob);
        verify(audit).record("bob", null, "CHANGE_OWN_PASSWORD", "User/bob", null, true, null);
    }

    /** An unlocked screen must not be enough to take the account over. */
    @Test
    void needsTheCurrentPassword() {
        assertRefused("bob", "guess", NEW, HttpStatus.BAD_REQUEST, "current password is wrong");
    }

    @Test
    void aMissingCurrentPasswordIsAWrongOne() {
        assertRefused("bob", null, NEW, HttpStatus.BAD_REQUEST, "current password is wrong");
    }

    @Test
    void refusesAShortPassword() {
        assertRefused("bob", CURRENT, "short", HttpStatus.BAD_REQUEST, "at least 8");
    }

    /** 40 characters, 80 bytes: the encoder would throw, and the user would see a 500. */
    @Test
    void refusesMoreThanBcryptReads() {
        assertRefused("bob", CURRENT, "ş".repeat(40), HttpStatus.BAD_REQUEST, "too long");
    }

    @Test
    void refusesTheSamePasswordAgain() {
        assertRefused("bob", CURRENT, CURRENT, HttpStatus.BAD_REQUEST, "same as the current");
    }

    @Test
    void anSsoAccountIsSentToItsProvider() {
        when(users.findByUsername("alice")).thenReturn(Optional.of(User.oidcProvisioned("alice", "USER")));

        assertThat(service.account("alice").passwordSource()).isEqualTo(AccountService.PasswordSource.SSO);
        assertRefused("alice", "", NEW, HttpStatus.CONFLICT, "identity provider");
    }

    /** DataInitializer puts the configured password back on every start. */
    @Test
    void theConfiguredAdminIsSentToTheConfiguration() {
        when(users.findByUsername("admin")).thenReturn(Optional.of(new User("admin", encoder.encode(CURRENT), "ADMIN")));

        assertThat(service.account("admin").passwordSource()).isEqualTo(AccountService.PasswordSource.CONFIGURATION);
        assertRefused("admin", CURRENT, NEW, HttpStatus.CONFLICT, "KUBEMIND_ADMIN_PASSWORD");
    }

    @Test
    void anAdminNobodyConfiguredManagesTheirOwnPassword() {
        when(users.findByUsername("admin")).thenReturn(Optional.of(new User("admin", encoder.encode(CURRENT), "ADMIN")));

        var unconfigured = new AccountService(users, encoder, audit, "admin", "");

        assertThat(unconfigured.account("admin").passwordSource()).isEqualTo(AccountService.PasswordSource.KUBEMIND);
    }

    @Test
    void aDeletedAccountIsNotFound() {
        assertRefused("ghost", CURRENT, NEW, HttpStatus.NOT_FOUND, "no longer exists");
    }
}
