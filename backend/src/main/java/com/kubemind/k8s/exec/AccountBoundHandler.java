package com.kubemind.k8s.exec;

import com.kubemind.auth.AccountSessions;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * Closes a terminal once the login that opened it is over: signed out, or the
 * account deleted, given another role or another password.
 *
 * The security filters only see the handshake, so without this a deleted ADMIN
 * kept a cluster-admin shell for as long as the tab stayed open.
 *
 * Asks the database rather than waiting to be told, so it also works when the
 * account was changed through another replica. Each terminal has its own virtual
 * thread: the shared @Scheduled thread can be busy for minutes with an AI summary.
 */
class AccountBoundHandler extends WebSocketHandlerDecorator {

    static final Duration CHECK_EVERY = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(AccountBoundHandler.class);
    private static final String HTTP_SESSION = AccountBoundHandler.class.getName() + ".httpSession";

    private final AccountSessions accounts;
    private final Duration checkEvery;

    AccountBoundHandler(WebSocketHandler delegate, AccountSessions accounts, Duration checkEvery) {
        super(delegate);
        this.accounts = accounts;
        this.checkEvery = checkEvery;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        // First: the delegate can spend minutes here, waiting for a pod to start.
        Thread.ofVirtual().name("exec-account/" + session.getId()).start(() -> watch(session));
        super.afterConnectionEstablished(session);
    }

    private void watch(WebSocketSession session) {
        try {
            while (session.isOpen()) {
                Thread.sleep(checkEvery);
                if (session.isOpen() && !isCurrent(session)) {
                    log.info("Closing a terminal of '{}': its login is over, or the account was deleted or changed",
                        session.getPrincipal() == null ? "unknown" : session.getPrincipal().getName());
                    session.close(CloseStatus.POLICY_VIOLATION.withReason("Your login has ended"));
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            log.warn("Could not close a terminal cleanly: {}", e.getMessage());
        }
    }

    private boolean isCurrent(WebSocketSession session) {
        if (!(session.getPrincipal() instanceof Authentication auth)
            || !(session.getAttributes().get(HTTP_SESSION) instanceof HttpSession httpSession)) {
            return false;
        }
        try {
            return accounts.isCurrent(auth, httpSession);
        } catch (RuntimeException e) {
            // A database hiccup says nothing about the account. Ask again next time.
            log.warn("Could not check the account behind a terminal: {}", e.getMessage());
            return true;
        }
    }

    /** Keeps the session itself, not a copy of its attributes, so a changed own password is followed. */
    static class RememberHttpSession implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Map<String, Object> attributes) {
            if (request instanceof ServletServerHttpRequest servlet) {
                HttpSession session = servlet.getServletRequest().getSession(false);
                if (session != null) attributes.put(HTTP_SESSION, session);
            }
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Exception exception) {
        }
    }
}
