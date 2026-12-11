package com.kubemind.auth;

import jakarta.servlet.http.HttpSession;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Your own account, for any role. There is no id in the path on purpose: the
 * session says whose account it is. {@link UserController} is the ADMIN view
 * of everyone's.
 *
 * Deliberately no {@code @Valid}: a constraint error carries the rejected
 * value, and here every value is a password.
 */
@RestController
@RequestMapping("/api/account")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    public record ChangePasswordRequest(String currentPassword, String newPassword) {

        /** A record's generated toString would print both. */
        @Override
        public String toString() {
            return "ChangePasswordRequest[]";
        }
    }

    @GetMapping
    public AccountService.AccountDto account(Authentication auth) {
        return accountService.account(auth.getName());
    }

    @PutMapping("/password")
    public ResponseEntity<Void> changePassword(@RequestBody ChangePasswordRequest request, Authentication auth,
                                               HttpSession session) {
        String hash = accountService.changePassword(auth.getName(), request.currentPassword(), request.newPassword());
        // Every other session of this account ends here: see AccountSessions.
        AccountSessions.bind(session, hash);
        return ResponseEntity.noContent().build();
    }
}
