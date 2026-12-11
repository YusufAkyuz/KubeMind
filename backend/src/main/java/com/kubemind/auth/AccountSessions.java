package com.kubemind.auth;

import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Whether a login still matches the account behind it: not deleted, and with the
 * role and password it signed in with. A session holds its own copy of the role,
 * so nothing else would notice.
 */
@Component
public class AccountSessions {

    /** The password hash the login was made against. Absent for SSO, which has none. */
    private static final String PASSWORD_HASH = AccountSessions.class.getName() + ".passwordHash";

    private final UserRepository userRepository;

    public AccountSessions(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** Ties the session to the password as it is now. A local login that skips this is refused. */
    static void bind(HttpSession session, String passwordHash) {
        session.setAttribute(PASSWORD_HASH, passwordHash);
    }

    /** Throws a DataAccessException when the database can't say. */
    public boolean isCurrent(Authentication auth, HttpSession session) {
        Object signedInWith;
        try {
            signedInWith = session.getAttribute(PASSWORD_HASH);
        } catch (IllegalStateException e) {
            return false; // signed out or expired
        }
        return userRepository.findByUsername(auth.getName())
            .filter(user -> auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_" + user.getRole())))
            .filter(user -> Objects.equals(user.getPasswordHash(), signedInWith))
            .isPresent();
    }
}
