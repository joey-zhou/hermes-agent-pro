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
| **Access & RBAC** | `io.github.joeyzhou.hermes.auth` | Tenant resolution, `ORG_ADMIN` / `BUILDER` / `MEMBER` RBAC via Sa-Token, encrypted user credentials, and profile access isolation |
| **Channel Bridges** | `io.github.joeyzhou.hermes.channel` | Web SSE workspace gateway, Feishu event/card-action webhooks, and WeCom SHA-1 signature-verified callback adapters |
| **Policy & ONNX Guard** | `io.github.joeyzhou.hermes.guard` | Four-tier execution rules (`ALLOW` / `BLOCK` / `SELF_CONFIRM` / `REQUIRE_APPROVAL`), hidden Unicode Tag sanitizer, reversible request-scoped PII redaction, pure-Java HuggingFace `tokenizer.json` (BPE/Unigram/WordPiece) engine, and in-JVM ONNX Runtime (default Apache-2.0 `zzq980308/shield-onnx-bi`) with dynamic `id2label` resolution and Fail-Closed fallback |
| **Approval Workflow** | `io.github.joeyzhou.hermes.approval` | Inline requester self-confirmation (`cfm_*`) for local sensitive actions; contextual manager tickets (`apr_*`) with `taskContext`, 5-minute auto-expiry, withdraw, 24h departmental exemption, and post-approval resume |
| **Model Proxy & Ledger** | `io.github.joeyzhou.hermes.ledger` | OpenAI/Anthropic-compatible streaming proxy on JDK 25 virtual threads; real-time USD/CNY token metering, soft alerts, and atomic Redis Lua micro-USD hard circuit breakers |
| **Runtime Pool Manager** | `io.github.joeyzhou.hermes.runtime` | Versioned `HermesRuntimeAdapter` and `ProfilePoolManager` orchestrating isolated Hermes v1.1.2 processes or containers (`PROCESS_PROFILE` / `DOCKER_CONTAINER`) |
| **Memory Routing Policy** | `io.github.joeyzhou.hermes.memory` | Multi-provider memory routing by `(tenant, dept, sensitivityLevel)` across `HERMES_LOCAL`, `PGVECTOR`, `QDRANT`, `REDIS_VEC`, `MEM0`, and `HONCHO` with Fail-Closed cross-zone read denial and `X-Hermes-Memory-*` header injection |
| **Internal Profile Catalog** | `io.github.joeyzhou.hermes.catalog` | Approval-gated template marketplace (`DRAFT → PENDING_REVIEW → PUBLISHED → DEPRECATED`) locking tool tiers, budgets, guard strictness, sensitivity levels, and skill/MCP allowlists on clone |
| **Voice Plugin** *(Optional)* | `io.github.joeyzhou.hermes.voice` | Feature-flagged (`hermes.voice.enabled=true`) WebSocket/REST voice & ESP32-S3 bridge with Clean-Room Apache-2.0 speaker verification gate and `ExternalAgentAdapter` SPI |
| **Audit & Observability** | `io.github.joeyzhou.hermes.audit` | Append-only MySQL audit events (user, profile, model, token delta, guard verdict, approval ticket, latency) + Actuator health/metrics |
| **Frontend Console** | `web/` | Vue 3.5 + TypeScript 5.9 + Ant Design Vue 4.2 enterprise console (dual-chamber workspace, approval queue, memory routing & simulator, profile catalog, budget ledger, profile & guard policy panel, audit log) |

---

## 3. Request & Security Data Flow

1. **Ingress & Authentication**: A user sends a prompt via the Vue Web Console, Feishu/WeCom, or an optional voice terminal. `auth` resolves `(tenantId, departmentId, userId, role)` and verifies access to the target Hermes profile.
2. **Pre-Flight Safety Check**: `guard` scans input text (and any attached MCP/file payloads) for hidden Unicode smuggling, known destructive patterns, and optional local ONNX prompt-injection scores. Configured PII entities can be replaced with reversible request-scoped tokens (`[PII_PHONE_1]`).
3. **Runtime Dispatch**: `runtime` forwards the request to the tenant's isolated Hermes v1.0 instance over the internal Docker network.
4. **Controlled LLM Egress**: When Hermes calls an LLM, traffic routes through `ledger` using a scoped virtual key. `ledger` enforces tenant/user budgets in Redis before forwarding to the configured upstream model provider and records exact token usage.
5. **Tiered Approval & Interception**:
   - **Absolute Redline (`BLOCK`)**: Secret reads (`.env` / `~/.ssh` / private keys), exfiltration commands, or hidden Unicode Tag injections are hard-blocked immediately (`HTTP 403`) without creating approval spam.
   - **Local Sensitive (`SELF_CONFIRM`)**: Commands like `rm -rf` generate an inline self-confirm ticket (`cfm_*`) handled solely by the operator without entering the manager queue.
   - **Irreversible Org-Critical (`REQUIRE_APPROVAL`)**: Commands like `DROP TABLE` / `TRUNCATE` / `shutdown` create a contextual ticket (`apr_*`) carrying recent conversation `taskContext`, 5-minute auto-expiry, non-blocking chat, requester cancel, optional 24h departmental exemption, and Feishu/WeCom interactive approval cards. Execution resumes automatically upon approval.
6. **Audit & Response**: Output is restored (if reversible PII masking was active), streamed back to the caller, and logged immutably to `audit`.

---

## 4. Storage & Infrastructure Topology

- **MySQL 8.4**: Source of truth for tenants, users, roles, profile definitions, approval tickets, budget policies, model price catalogs, and audit logs (managed via Flyway migrations).
- **Redis 7.4**: Distributed Sa-Token sessions and atomic micro-USD integer budget counters via Redis Lua scripts (zero floating-point drift under concurrent virtual-thread bursts).
- **Isolated Runtime Volumes**: Per-tenant mounted profile directories (`./data/profiles/<tenant_id>/<profile_id>`) with strict filesystem boundaries and non-root execution defaults.

---

## 5. Optional Plugin Extension Points

- **Voice & Speaker Gate (`SpeakerVerificationGate` / `VoiceBridgeService`)**: Decoupled feature-flagged plugin (`hermes.voice.enabled=true`) allowing WebRTC browsers or ESP32-S3 audio endpoints to invoke isolated Hermes sessions behind a Clean-Room Apache-2.0 speaker verification gate and approval workflow.
- **Runtime & External Agent Adapters (`HermesRuntimeAdapter` / `ExternalAgentAdapter`)**: While `NousResearch/hermes-agent` v1.0 is the primary runtime driver via `HttpHermesRuntimeAdapter`, `ExternalAgentAdapter` (with built-in `OpenClawGatewayAdapter`) allows connecting compatible external agent gateways under the same budget, guard, and voice governance layer.
