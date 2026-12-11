package com.kubemind.k8s.exec;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodList;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.dsl.ExecWatch;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.PodResource;
import org.junit.jupiter.api.Test;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractEphemeralExecHandlerTest {

    /** Otherwise the pod and its cluster-admin binding stay behind until the reaper's next round. */
    @Test
    void cleansUpWhatWasProvisionedForATerminalClosedMeanwhile() throws Exception {
        var client = mock(KubernetesClient.class);
        MixedOperation<Pod, PodList, PodResource> pods = mock();
        PodResource pod = mock(RETURNS_DEEP_STUBS);
        var watch = mock(ExecWatch.class);
        when(client.pods()).thenReturn(pods);
        when(pods.inNamespace("ns")).thenReturn(pods);
        when(pods.withName("pod")).thenReturn(pod);
        when(pod.inContainer("c").redirectingInput().redirectingOutput().withTTY()
            .usingListener(any()).exec("sh")).thenReturn(watch);
        var cleanup = mock(Runnable.class);
        var guard = mock(ExecClusterAccessGuard.class);
        when(guard.permits(any(), anyLong())).thenReturn(true);
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("s1");
        when(session.getUri()).thenReturn(URI.create("ws://localhost/ws/exec-cluster?clusterId=1"));

        var handler = new AbstractEphemeralExecHandler(new ObjectMapper(), guard) {
            @Override
            protected Provisioned provision(WebSocketSession s, MultiValueMap<String, String> params) {
                afterConnectionClosed(session, CloseStatus.GOING_AWAY);
                return new Provisioned(client, "ns", "pod", "c", new String[] {"sh"}, cleanup);
            }
        };
        handler.afterConnectionEstablished(session);

        verify(cleanup, times(1)).run();
        verify(watch).close();
    }
}
