package com.kubemind.k8s;

import com.kubemind.audit.AuditService;
import com.kubemind.cluster.ClusterClientFactory;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.LocalPortForward;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A tunnel goes to one pod. These cover what happens around that: which pod
 * and port it picks, and that it follows the Service when its pod is replaced
 * (a rollout restart used to leave the open tab failing until Forward was
 * clicked again). The tunnel itself is a stand-in; the API server is Fabric8's.
 */
@EnableKubernetesMockClient(crud = true)
class PortForwardReconnectTest {

    KubernetesClient client; // injected by @EnableKubernetesMockClient

    private final MutableClock clock = new MutableClock();
    private final AuditService audit = mock(AuditService.class);
    private final List<String> tunnelsOpened = new ArrayList<>();
    private final List<LocalPortForward> forwards = new ArrayList<>();
    private PortForwardService service;

    @BeforeEach
    void setUp() {
        var factory = mock(ClusterClientFactory.class);
        when(factory.getClient(0L)).thenReturn(client);
        service = new PortForwardService(factory, audit, new PortForwardProperties("", "http", null), clock) {
            @Override
            Tunnel openTunnel(KubernetesClient c, String ns, Pod pod, int targetPort) {
                LocalPortForward forward = mock(LocalPortForward.class);
                when(forward.getLocalAddress()).thenReturn(InetAddress.getLoopbackAddress());
                when(forward.getLocalPort()).thenReturn(40000 + forwards.size());
                forwards.add(forward);
                tunnelsOpened.add(pod.getMetadata().getName() + ":" + targetPort);
                return new Tunnel(pod.getMetadata().getName(), forward, false);
            }
        };
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("web").withNamespace("default").endMetadata()
            .withNewSpec().withSelector(Map.of("app", "web"))
                .addNewPort().withName("dns").withPort(53).withProtocol("UDP").endPort()
                .addNewPort().withName("dns-tcp").withPort(53).withProtocol("TCP").endPort()
                .addNewPort().withName("http").withPort(80).withNewTargetPort(8080).endPort()
            .endSpec().build()).create();
    }

    @Test
    void picksAReadyPodOverOneShuttingDownOrNotReady() {
        pod("web-old", true, true);
        pod("web-unready", false, false);
        pod("web-new", true, false);

        service.open("alice", 0L, "default", "web", 80);

        assertThat(tunnelsOpened).containsExactly("web-new:8080");
    }

    @Test
    void neverPicksAUdpPort() {
        pod("web-1", true, false);

        service.open("alice", 0L, "default", "web", null);
        service.open("alice", 0L, "default", "web", 53);

        // First TCP port by default, and the TCP one when 53 is listed for both.
        assertThat(tunnelsOpened).containsExactly("web-1:53", "web-1:53");
        assertThat(PortForwardService.isTcp(client.services().inNamespace("default").withName("web").get()
            .getSpec().getPorts().get(0))).isFalse();
    }

    @Test
    void refusesAServiceWithOnlyUdpPorts() {
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("dns").withNamespace("default").endMetadata()
            .withNewSpec().withSelector(Map.of("app", "web"))
                .addNewPort().withPort(53).withProtocol("UDP").endPort()
            .endSpec().build()).create();
        pod("web-1", true, false);

        assertThatThrownBy(() -> service.open("alice", 0L, "default", "dns", null))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("TCP only");
        assertThatThrownBy(() -> service.open("alice", 0L, "default", "dns", 53))
            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("TCP only");
    }

    @Test
    void followsTheServiceToANewPodWhenTheOldOneIsReplaced() throws Exception {
        pod("web-a", true, false);
        String id = service.open("alice", 0L, "default", "web", 80).sessionId();
        int first = service.touch(id, "alice").port();

        client.pods().inNamespace("default").withName("web-a").delete();
        pod("web-b", true, false);
        clock.advance(PortForwardService.POD_CHECK_INTERVAL.plusSeconds(1));

        int second = service.touch(id, "alice").port();

        assertThat(second).isNotEqualTo(first);
        assertThat(tunnelsOpened).containsExactly("web-a:8080", "web-b:8080");
        verify(forwards.get(0)).close();
        verify(audit).record(eq("alice"), eq(0L), eq("OPEN_PORT_FORWARD"), eq("Service/default/web"),
            eq(Map.of("pod", "web-b", "port", 8080, "tls", false, "reconnectedFrom", "web-a")), eq(true), any());
    }

    @Test
    void keepsTheTunnelWhileItsPodIsThereAndAsksAtMostEveryInterval() {
        pod("web-a", true, false);
        String id = service.open("alice", 0L, "default", "web", 80).sessionId();

        client.pods().inNamespace("default").withName("web-a").delete();
        pod("web-b", true, false);
        service.touch(id, "alice"); // within the interval: not asked yet

        assertThat(tunnelsOpened).containsExactly("web-a:8080");
    }

    @Test
    void keepsTheOldTunnelWhenNoPodCanReplaceIt() {
        pod("web-a", true, false);
        String id = service.open("alice", 0L, "default", "web", 80).sessionId();
        int first = service.touch(id, "alice").port();

        client.pods().inNamespace("default").withName("web-a").delete();
        clock.advance(PortForwardService.POD_CHECK_INTERVAL.plusSeconds(1));

        assertThat(service.touch(id, "alice").port()).isEqualTo(first);
        assertThat(tunnelsOpened).hasSize(1);
    }

    private void pod(String name, boolean ready, boolean terminating) {
        var meta = new PodBuilder().withNewMetadata().withName(name).withNamespace("default")
            .withLabels(Map.of("app", "web"));
        // The API server sets deletionTimestamp itself; a finalizer holds the
        // deleted pod there, shutting down, as during a rollout.
        if (terminating) meta = meta.withFinalizers("example.com/hold");
        client.pods().inNamespace("default").resource(meta.endMetadata()
            .withNewSpec().addNewContainer().withName("app").endContainer().endSpec()
            .withNewStatus().withPhase("Running")
                .addNewCondition().withType("Ready").withStatus(ready ? "True" : "False").endCondition()
            .endStatus().build()).create();
        if (terminating) {
            client.pods().inNamespace("default").withName(name).delete();
            assertThat(client.pods().inNamespace("default").withName(name).get().getMetadata().getDeletionTimestamp())
                .isNotNull();
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-11T20:00:00Z");

        void advance(java.time.Duration d) { now = now.plus(d); }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
