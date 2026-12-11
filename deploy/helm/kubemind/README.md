# KubeMind

A web-based, AI-assisted Kubernetes dashboard. This chart deploys the backend
(Spring Boot), frontend (nginx), and — optionally — a pgvector-enabled
PostgreSQL and an Ollama instance, so a bare `helm install` yields a fully
working system.

## ⚠️ Before you install

- **Pick a privilege mode** with `rbac.clusterAdmin`. The default (`true`) binds
  the backend ServiceAccount to `cluster-admin`, which the Cluster Terminal,
  Node Shell and RBAC-object creation genuinely require. Set it to `false` for
  **restricted mode**: a narrower ClusterRole is bound and those three features
  switch off, so the UI never offers what the API server would refuse. See the
  security note at the top of `values.yaml`.
- **Never expose KubeMind directly to the internet.** Put it behind an
  ingress with TLS and network-level access control (VPN/allowlist), or keep
  ingress disabled and use `kubectl port-forward`.

### Restricted mode

```console
helm install kubemind kubemind/kubemind -n kubemind --create-namespace \
  --set rbac.clusterAdmin=false \
  --set auth.adminPassword=<password> \
  --set postgresql.password=<password>
```

Still works: browsing every resource, scaling, restarting, deleting, editing
YAML for the allowlisted kinds, pod terminals, logs, port-forwarding, Helm, and
all the AI features. Switched off: the Cluster Terminal, the Node Shell, and
creating or editing RBAC objects — the last because whoever can write a
RoleBinding can grant themselves cluster-admin, which would make the mode
pointless.

Restricted mode still reads Secrets cluster-wide (the Secrets page and Helm both
need it) and can exec into pods. Read
`templates/clusterrole-restricted.yaml` before assuming it fits your
environment.

## Install

```console
helm repo add kubemind https://yusufakyuz.github.io/KubeMind
helm repo update

helm install kubemind kubemind/kubemind \
  --namespace kubemind --create-namespace \
  --set auth.adminPassword=<password> \
  --set auth.encryptionKey=$(openssl rand -base64 32) \
  --set postgresql.password=<password>
```

The first login uses `admin` / the password you set above. That account's password always
comes from `auth.adminPassword`: change it there, not in the UI. `auth.encryptionKey`
is only required if you plan to register remote clusters (the built-in local
cluster works without it).

### Hosted AI model

```console
kubectl create namespace kubemind
helm install kubemind kubemind/kubemind -n kubemind \
  --set auth.adminPassword=<password> \
  --set postgresql.password=<password> \
  --set ai.provider=anthropic \
  --set ai.model=<model your account can use> \
  --set ai.apiKey=<key>
```

This sends resource specs, events and logs to the provider, with recognised
credentials removed — read the `ai` block in `values.yaml` first. The bundled
Ollama shrinks to the embedding model; add `--set ollama.enabled=false` to run
without it.

Switching an existing install restarts the backend and Ollama pods. Downloaded
models stay in their volume, and PostgreSQL is not touched.

## Configuration

See `values.yaml` for the full set of options and inline documentation. Key
sections:

| Key | Description |
|---|---|
| `auth.adminPassword` | Required. Seeds the first admin login on startup. |
| `auth.encryptionKey` | Encrypts stored kubeconfigs for registered remote clusters. |
| `postgresql.enabled` | `true` deploys a bundled pgvector-enabled Postgres; `false` requires `postgresql.external`. |
| `ai.provider` | `""` (default): starts on Ollama, and an ADMIN can switch under **Settings → AI** in the UI. `ollama`, `openai` (or anything OpenAI-compatible) or `anthropic`: fixed here, and that page is read-only. |
| `ai.model`, `ai.apiKey` | Required for a hosted provider. With `auth.existingSecret`, store the key there as `ai-api-key`. |
| `ai.baseUrl` | OpenAI-compatible server or proxy, e.g. `https://openrouter.ai/api/v1`. |
| `ai.backgroundSummaries` | Unprompted incident summaries. Unset: off when the model is outside your network. |
| `ollama.enabled` | `true` deploys a bundled Ollama and pulls the chat/embedding models on first start; `false` requires `ollama.external.baseUrl`. |
| `rbac.clusterAdmin` | Must stay `true` for the current feature set — see the security note in `values.yaml`. |
| `ingress.enabled` | Off by default; enable and configure a TLS-terminating ingress before exposing KubeMind beyond `port-forward`. |
| `replicaCount` | Login sessions are in-memory — more than 1 replica needs sticky sessions on your ingress. |

## Uninstall

```console
helm uninstall kubemind -n kubemind
```

Persistent volumes (Postgres/Ollama storage) are not deleted automatically —
remove them manually if you don't need the data.

## Links

- [Source](https://github.com/YusufAkyuz/KubeMind)
- [Issues](https://github.com/YusufAkyuz/KubeMind/issues)
