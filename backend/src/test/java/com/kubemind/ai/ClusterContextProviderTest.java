package com.kubemind.ai;

import com.kubemind.cluster.ClusterClientFactory;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@EnableKubernetesMockClient(crud = true)
class ClusterContextProviderTest {

    KubernetesClient client; // injected by @EnableKubernetesMockClient

    private ClusterContextProvider provider;

    @BeforeEach
    void setUp() {
        var factory = mock(ClusterClientFactory.class);
        when(factory.getClient(0L)).thenReturn(client);
        provider = new ClusterContextProvider(factory);
    }

    @Test
    void summaryIncludesServiceCountAndDetail() {
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("web-svc").withNamespace("default").endMetadata()
            .withNewSpec().withType("ClusterIP").endSpec()
            .build()).create();
        client.services().inNamespace("default").resource(new ServiceBuilder()
            .withNewMetadata().withName("api-svc").withNamespace("default").endMetadata()
            .withNewSpec().withType("NodePort").endSpec()
            .build()).create();

        String summary = provider.summarize(0L);

        assertThat(summary).contains("=== SERVICES (total: 2) ===")
            .contains("default/web-svc: ClusterIP")
            .contains("default/api-svc: NodePort");
    }

    @Test
    void summaryIncludesDeploymentReadyCounts() {
        client.apps().deployments().inNamespace("default").resource(new DeploymentBuilder()
            .withNewMetadata().withName("web").withNamespace("default").endMetadata()
            .withNewSpec().withReplicas(3).endSpec()
            .withNewStatus().withReadyReplicas(2).endStatus()
            .build()).create();

        String summary = provider.summarize(0L);

        assertThat(summary).contains("=== DEPLOYMENTS (total: 1) ===")
            .contains("default/web: 2/3 ready");
    }

    @Test
    void aHealthyPodNamedInTheQuestionGetsItsOwnLine() {
        pod("my-pod", null);
        pod("checkout-api-7c9d8f6b5-x2k2p", "ReplicaSet");
        pod("web-1", null);

        String summary = provider.summarize(0L, "my-pod var mı? checkout-api neden çalışıyor?");

        assertThat(summary).contains("=== PODS NAMED IN THE QUESTION ===")
            .contains("- default/my-pod: Running, ready 1/1, restarts 0, node kind-node, owner none (standalone pod)")
            .contains("- default/checkout-api-7c9d8f6b5-x2k2p: Running")
            .contains("owner ReplicaSet/checkout-api-7c9d8f6b5")
            .doesNotContain("default/web-1:");
    }

    @Test
    void aWordInsideAPodNameIsNotAMention() {
        pod("my-web-pod", null);

        assertThat(provider.summarize(0L, "is the web up?")).doesNotContain("PODS NAMED IN THE QUESTION");
        assertThat(provider.summarize(0L)).doesNotContain("PODS NAMED IN THE QUESTION");
    }

    @Test
    void recentUserTurnsCountAsTheConversation() {
        var session = java.util.UUID.randomUUID();
        var asked = new ChatMessage(session, ChatMessage.ROLE_USER, "my-pod nerede?", null);
        var answered = new ChatMessage(session, ChatMessage.ROLE_ASSISTANT, "other-pod", "m");

        String text = ChatController.recentUserText(java.util.List.of(asked, answered), "sil onu");

        assertThat(text).contains("sil onu").contains("my-pod").doesNotContain("other-pod");
    }

    private void pod(String name, String ownerKind) {
        var meta = new PodBuilder().withNewMetadata().withName(name).withNamespace("default");
        if (ownerKind != null) {
            meta = meta.addNewOwnerReference().withKind(ownerKind)
                .withName(name.substring(0, name.lastIndexOf('-'))).endOwnerReference();
        }
        client.pods().inNamespace("default").resource(meta.endMetadata()
            .withNewSpec().withNodeName("kind-node").endSpec()
            .withNewStatus().withPhase("Running")
                .addNewContainerStatus().withName("app").withReady(true).withRestartCount(0).endContainerStatus()
            .endStatus()
            .build()).create();
    }

    @Test
    void summaryReportsZeroServicesWhenNoneExist() {
        String summary = provider.summarize(0L);

        assertThat(summary).contains("=== SERVICES (total: 0) ===");
    }
}
