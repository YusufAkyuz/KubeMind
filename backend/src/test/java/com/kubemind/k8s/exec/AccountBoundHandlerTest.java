package com.kubemind.k8s.exec;

import com.kubemind.auth.AccountSessions;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountBoundHandlerTest {

    private final TestingAuthenticationToken eve = new TestingAuthenticationToken("eve", null, "ROLE_ADMIN");
    private final HttpSession http = new MockHttpSession();
    private final AccountSessions accounts = mock(AccountSessions.class);
    private final WebSocketHandler shell = mock(WebSocketHandler.class);
    private final WebSocketSession terminal = mock(WebSocketSession.class);
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final AccountBoundHandler handler = new AccountBoundHandler(shell, accounts, Duration.ofMillis(10));

    @BeforeEach
    void setUp() throws Exception {
        var request = new MockHttpServletRequest();
        request.setSession(http);
        Map<String, Object> attributes = new HashMap<>();
        new AccountBoundHandler.RememberHttpSession()
            .beforeHandshake(new ServletServerHttpRequest(request), null, shell, attributes);
        when(terminal.getAttributes()).thenReturn(attributes);
        when(terminal.getPrincipal()).thenReturn(eve);
        when(terminal.isOpen()).thenAnswer(i -> open.get());
        doAnswer(i -> { open.set(false); return null; }).when(terminal).close(any());
    }

    private static CloseStatus refused() {
        return argThat(s -> s.getCode() == CloseStatus.POLICY_VIOLATION.getCode());
    }

    @Test
    void closesOnceTheAccountIsNoLongerTheOneThatSignedIn() throws Exception {
        when(accounts.isCurrent(eve, http)).thenReturn(true, true, false);
        handler.afterConnectionEstablished(terminal);
        verify(terminal, timeout(2000)).close(refused());
        verify(accounts, atLeast(3)).isCurrent(eve, http);
    }

    @Test
    void leavesItOpenWhileNothingChanges() throws Exception {
        when(accounts.isCurrent(eve, http)).thenReturn(true);
        handler.afterConnectionEstablished(terminal);
        verify(accounts, timeout(2000).atLeast(5)).isCurrent(eve, http);
        verify(terminal, never()).close(any());
        open.set(false);
    }

    @Test
    void aDatabaseOutageDoesNotCloseItAndTheNextCheckStillRuns() throws Exception {
        when(accounts.isCurrent(eve, http))
            .thenThrow(new DataAccessResourceFailureException("down")).thenReturn(true).thenReturn(false);
        handler.afterConnectionEstablished(terminal);
        verify(terminal, timeout(2000)).close(refused());
        verify(accounts, atLeast(3)).isCurrent(eve, http);
    }

    /** A cluster terminal can wait three minutes for its image. */
    @Test
    void alsoWatchesWhileThePodIsStillStarting() throws Exception {
        var starting = new CountDownLatch(1);
        doAnswer(i -> { starting.await(); return null; }).when(shell).afterConnectionEstablished(any());
        var connect = Thread.ofVirtual().start(() -> {
            try {
                handler.afterConnectionEstablished(terminal);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        verify(terminal, timeout(2000)).close(refused());
        starting.countDown();
        connect.join();
    }

    @Test
    void stopsAskingOnceTheTerminalIsClosed() throws Exception {
        open.set(false);
        handler.afterConnectionEstablished(terminal);
        verify(accounts, after(100).never()).isCurrent(any(), any());
    }
}
