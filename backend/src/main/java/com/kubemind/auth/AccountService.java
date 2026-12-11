package com.kubemind.auth;

import com.kubemind.audit.AuditService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

/** What people can do with their own account, whatever their role. */
@Service
public class AccountService {

    private static final int MIN_PASSWORD = 8;
    /** bcrypt reads no further, and the encoder refuses anything longer. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final String configuredAdmin;

    public AccountService(UserRepository userRepository, PasswordEncoder passwordEncoder, AuditService auditService,
                          @Value("${kubemind.admin.username:admin}") String adminUsername,
                          @Value("${kubemind.admin.password:}") String adminPassword) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.configuredAdmin = adminPassword == null || adminPassword.isBlank() ? null : adminUsername;
    }

    /** Where this account's password is kept, and so where it can be changed. */
    public enum PasswordSource {
        /** Here. */
        KUBEMIND,
        /** KUBEMIND_ADMIN_PASSWORD: {@link DataInitializer} puts that value back on every start. */
        CONFIGURATION,
        /** The identity provider; KubeMind has none. */
        SSO
    }

    public record AccountDto(String username, String role, PasswordSource passwordSource) {}

    public AccountDto account(String username) {
        User user = find(username);
        return new AccountDto(user.getUsername(), user.getRole(), passwordSource(user));
    }

    /** Returns the new hash, for keeping the session that made the change signed in. */
    @Transactional
    public String changePassword(String username, String currentPassword, String newPassword) {
        String ref = "User/" + username;
        try {
            User user = find(username);
            switch (passwordSource(user)) {
                case SSO -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This account signs in through your identity provider. Change its password there.");
                // Accepting it would look like it worked until the next restart
                // brings the old password back, possibly the one being retired.
                case CONFIGURATION -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This account's password is set by KUBEMIND_ADMIN_PASSWORD on the server. Change it there.");
                case KUBEMIND -> { }
            }
            // Not a 401: the session is fine, and that status means "signed out" to the UI.
            if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
                throw bad("The current password is wrong.");
            }
            if (newPassword == null || newPassword.isBlank() || newPassword.length() < MIN_PASSWORD) {
                throw bad("The new password must be at least " + MIN_PASSWORD + " characters.");
            }
            if (newPassword.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
                throw bad("The new password is too long. The limit is " + MAX_PASSWORD_BYTES
                    + " characters, fewer with accented letters or symbols.");
            }
            if (newPassword.equals(currentPassword)) {
                throw bad("The new password is the same as the current one.");
            }
            user.setPasswordHash(passwordEncoder.encode(newPassword));
            userRepository.save(user);
            auditService.record(username, null, "CHANGE_OWN_PASSWORD", ref, null, true, null);
            return user.getPasswordHash();
        } catch (ResponseStatusException e) {
            auditService.record(username, null, "CHANGE_OWN_PASSWORD", ref, null, false, e.getReason());
            throw e;
        }
    }

    private PasswordSource passwordSource(User user) {
        if (!"local".equals(user.getIdentityProvider())) return PasswordSource.SSO;
        return user.getUsername().equals(configuredAdmin) ? PasswordSource.CONFIGURATION : PasswordSource.KUBEMIND;
    }

    private User find(String username) {
        return userRepository.findByUsername(username)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "This account no longer exists."));
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
