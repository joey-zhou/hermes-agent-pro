# Architecture Design — `hermes-agent-pro`

## 1. Core Design Philosophy

`hermes-agent-pro` acts as a **stateless, horizontally scalable enterprise control plane** sitting in front of isolated [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) runtimes.

Key architectural principles:
1. **Loose Coupling with Upstream**: Never fork or rewrite Hermes Agent's internal Python reasoning loop. Communicate exclusively through versioned runtime adapters (HTTP / JSON-RPC / SSE / containerized process supervision) so upstream upgrades (`v1.0.x`+) remain drop-in compatible.
2. **Hard Tenant & Secret Isolation**: Every tenant or profile group runs inside an isolated filesystem/container boundary with dedicated memory paths. Raw upstream LLM provider keys are **never** injected into untrusted agent sandboxes; instead, agent containers receive short-lived scoped proxy tokens pointing back to the Java Model Gateway.
3. **Defense-in-Depth Before Execution**: Security checks run deterministically before messages or tool arguments reach the agent or host resources (static rules + optional sub-15ms in-JVM ONNX classifier + human approval gates).
4. **Java 25 Virtual Threads for High-Concurrency I/O**: Long-lived SSE streams, IM webhook callbacks, and concurrent proxy requests run on JDK 25 virtual threads without blocking platform thread pools.
5. **100% Self-Contained Build**: All backend and frontend modules live cleanly inside this single repository with standard public Maven Central and npm dependencies—no private artifact registries required to compile or run via Docker Compose.

---

## 2. Layered Module Topology

| Layer | Package / Directory | Responsibilities |
| :--- | :--- | :--- |
| **Access & RBAC** | `io.github.joeyzhou.hermes.auth` | Tenant resolution, `ORG_ADMIN` / `BUILDER` / `MEMBER` RBAC via Sa-Token, optional OIDC/LDAP federation, API token scoping |
| **Channel Bridges** | `io.github.joeyzhou.hermes.channel` | Web SSE gateway, Feishu/WeCom/DingTalk webhook & interactive card adapters, optional WebRTC/ESP32 voice bridge plugin |
| **Policy & ONNX Guard** | `io.github.joeyzhou.hermes.guard` | Deterministic command/path allowlists, reversible request-scoped PII redaction, optional local ONNX Runtime prompt-injection scoring |
| **Approval Workflow** | `io.github.joeyzhou.hermes.approval` | Intercepts high-risk tool calls (shell write, DB mutation, external HTTP), persists pending ticket, dispatches IM card, resumes or aborts execution |
| **Model Proxy & Ledger** | `io.github.joeyzhou.hermes.ledger` | OpenAI/Anthropic-compatible proxy endpoint for Hermes runtimes; real-time token metering, cost calculation, soft alerts, and hard Redis-backed circuit breakers |
| **Runtime Pool Manager** | `io.github.joeyzhou.hermes.runtime` | Lifecycle orchestration of isolated Hermes v1.0 containers/profiles (`create`, `health`, `recycle`, `quota`, `env injection`) |
| **Audit & Observability** | `io.github.joeyzhou.hermes.audit` | Immutable audit events (who invoked which profile, tool calls, approval verdicts, cost deltas) + Micrometer/Actuator metrics |
| **Frontend Console** | `web/` | Vue 3.5 + TypeScript 5.9 + Ant Design Vue 4.2 enterprise console (tenant dashboard, cost charts, approval queue, live audit viewer, workspace chat) |

---

## 3. Request & Security Data Flow

1. **Ingress & Authentication**: A user sends a prompt via the Vue Web Console, Feishu/WeCom, or an optional voice terminal. `auth` resolves `(tenantId, departmentId, userId, role)` and verifies access to the target Hermes profile.
2. **Pre-Flight Safety Check**: `guard` scans input text (and any attached MCP/file payloads) for hidden Unicode smuggling, known destructive patterns, and optional local ONNX prompt-injection scores. Configured PII entities can be replaced with reversible request-scoped tokens (`[PII_PHONE_1]`).
3. **Runtime Dispatch**: `runtime` forwards the request to the tenant's isolated Hermes v1.0 instance over the internal Docker network.
4. **Controlled LLM Egress**: When Hermes calls an LLM, traffic routes through `ledger` using a scoped virtual key. `ledger` enforces tenant/user budgets in Redis before forwarding to the configured upstream model provider and records exact token usage.
5. **High-Risk Tool Interception**: When a configured high-risk tool hook fires, `approval` suspends execution, persists a pending action record in MySQL, and pushes an interactive approval card to the assigned reviewer's IM app. Execution continues only upon signed approval.
6. **Audit & Response**: Output is restored (if reversible PII masking was active), streamed back to the caller, and logged immutably to `audit`.

---

## 4. Storage & Infrastructure Topology

- **MySQL 8.4**: Source of truth for tenants, users, roles, profile definitions, approval tickets, budget policies, model price catalogs, and audit logs (managed via Flyway migrations).
- **Redis 7.4**: Distributed session state, real-time atomic budget counters (`INCRBYFLOAT` / sliding-window quotas), approval lock keys, and runtime routing cache.
- **Isolated Runtime Volumes**: Per-tenant mounted profile directories (`./data/profiles/<tenant_id>/<profile_id>`) with strict filesystem boundaries and non-root execution defaults.

---

## 5. Optional Plugin Extension Points

- **Voice & Hardware Adapter (`VoiceBridgeAdapter`)**: Decoupled SPI interface allowing WebRTC browsers or ESP32-S3 audio endpoints to stream speech into a Hermes session with speaker-verification gating for privileged commands.
- **External Agent Runtime Adapter (`AgentRuntimeAdapter`)**: While `NousResearch/hermes-agent` v1.0 is the primary runtime driver, the adapter SPI allows connecting compatible local agent runtimes (e.g., OpenClaw gateways) under the same budget, guard, and voice governance layer.
