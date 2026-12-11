package com.kubemind.k8s.exec;

import com.kubemind.auth.AccountSessions;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ExecWebSocketHandler execHandler;
    private final NodeExecWebSocketHandler nodeExecHandler;
    private final ClusterTerminalWebSocketHandler clusterTerminalHandler;
    private final AccountSessions accounts;

    public WebSocketConfig(ExecWebSocketHandler execHandler,
                           NodeExecWebSocketHandler nodeExecHandler,
                           ClusterTerminalWebSocketHandler clusterTerminalHandler,
                           AccountSessions accounts) {
        this.execHandler = execHandler;
        this.nodeExecHandler = nodeExecHandler;
        this.clusterTerminalHandler = clusterTerminalHandler;
        this.accounts = accounts;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Spring's built-in origin check compares scheme+host+port, and behind
        // nginx's `Host $host` the port never matches (see SameHostOriginInterceptor),
        // so it's switched off with "*" and replaced by a hostname-only check. That
        // check is the real guard here, not defence-in-depth: session auth can't stop
        // another page from opening a socket with this browser's session cookie.
        addTerminal(registry, execHandler, "/ws/exec");
        addTerminal(registry, nodeExecHandler, "/ws/exec-node");
        addTerminal(registry, clusterTerminalHandler, "/ws/exec-cluster");
    }

    private void addTerminal(WebSocketHandlerRegistry registry, WebSocketHandler handler, String path) {
        registry.addHandler(new AccountBoundHandler(handler, accounts, AccountBoundHandler.CHECK_EVERY), path)
            .setAllowedOriginPatterns("*")
            .addInterceptors(new SameHostOriginInterceptor(), new AccountBoundHandler.RememberHttpSession());
    }
}
