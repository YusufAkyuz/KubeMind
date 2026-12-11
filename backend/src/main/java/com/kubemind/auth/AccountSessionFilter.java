package com.kubemind.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Ends a login once the account behind it is no longer the one that signed in:
 * deleted, given another role, or given another password.
 *
 * A session carries its own copy of the username and role, so without this a
 * deleted ADMIN kept every right until the session expired. Asking the database
 * on each request costs one indexed lookup and, unlike a session registry,
 * needs no bookkeeping and works with several replicas.
 *
 * Only new requests are checked. Open terminals have AccountBoundHandler for
 * this; a log or watch stream that is already open runs on.
 */
public class AccountSessionFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AccountSessionFilter.class);

    private final AccountSessions accounts;

    public AccountSessionFilter(AccountSessions accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        HttpSession session = request.getSession(false);
        if (session != null && auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
            boolean current;
            try {
                current = accounts.isCurrent(auth, session);
            } catch (DataAccessException e) {
                // Neither let an unchecked login through, nor end a good one over a database hiccup.
                log.error("Could not check the account behind a session", e);
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            if (!current) {
                log.info("Ended a session of '{}': the account was deleted or changed since it signed in", auth.getName());
                session.invalidate();
                SecurityContextHolder.clearContext();
            }
        }
        // Carries on as signed out, so the public routes still answer and the rest say 401.
        chain.doFilter(request, response);
    }
}
