<div align="center">

# hermes-agent-pro

**Enterprise Multi-Tenant Java Control Plane, RBAC Governance, Budget Circuit Breaker, Local ONNX Safety Guard & IM/Voice Bridge for [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent)**

[English](./README.md) | [简体中文](./README_CN.md) | [Architecture](./docs/ARCHITECTURE.md) | [Changelog](./CHANGELOG.md)

[![CI](https://github.com/joey-zhou/hermes-agent-pro/actions/workflows/ci.yml/badge.svg)](https://github.com/joey-zhou/hermes-agent-pro/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](./LICENSE)
[![Java](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F.svg)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F.svg)](https://spring.io/projects/spring-ai)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D.svg)](https://vuejs.org/)
[![Status](https://img.shields.io/badge/Status-v0.3.0%20Ready-10B981.svg)](#roadmap)

<br />

<img src="./docs/assets/demo.gif" alt="hermes-agent-pro 15-second walkthrough: multi-tenant isolation, four-tier guard & contextual approval, and $0.01 budget circuit breaker" width="100%" />

<sub>Live walkthrough: Finance ‖ R&amp;D 0% cross-tenant memory leakage · Four-tier guard &amp; contextual approval · $0.01 HTTP 429 hard budget circuit breaker</sub>

</div>

---

## Why `hermes-agent-pro`?

[`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) (v1.1.2) delivers a remarkable self-improving personal agent with video direction/editing, multi-machine control, faster multi-step Computer-Use, persistent memory, and multi-channel gateways. However, Hermes is fundamentally engineered around a **single-operator trust boundary**.

When engineering teams or enterprises attempt to roll out Hermes across departments on shared infrastructure, they immediately hit governance gaps:

| Dimension | Upstream `hermes-agent` v1.1.2 | `hermes-agent-pro` (Control Plane) |
| :--- | :--- | :--- |
| **Tenancy & Memory Routing** | Single memory-provider slot (`#24770`) and manual static `~/.hermes/profiles/` | Unified **Admin / Builder / Member** RBAC plus **multi-provider memory routing** (`PGVECTOR` / `QDRANT` / `REDIS_VEC` / `MEM0` / `HONCHO` / local) by department & sensitivity level with Fail-Closed cross-zone protection |
| **Profile Distribution** | Community/manual profile sharing (`#178486`) | **Internal controlled Profile Catalog** (`DRAFT → PENDING_REVIEW → PUBLISHED → DEPRECATED`) with locked tool tiers, budgets, and guard modes—members clone only approved templates |
| **Budget & Cost Control** | Per-provider API keys with no departmental hard cap (v1.1 defaults raise `goals.max_turns` and enable prompt suggestions) | Real-time **multi-provider token & cost ledger** with per-department/per-user daily & monthly hard circuit breakers plus safe v1.1 cost defaults |
| **Security & Tool Approval** | Autonomous shell, file, video generation, Computer-Use, and multi-machine execution | **Zero-GPU local ONNX prompt-injection & reversible PII guard (Apache-2.0, `135.9 MB` INT8 CPU)** + **four-tier execution governance** (redline hard-block, inline self-confirm, single-use approval & hourly quotas for v1.1 high-cost tools, and contextual manager approval) |
| **Enterprise Channels & Legacy Stack** | Personal chat bots (`hermes gateway setup`) | Native **WeCom / Feishu / DingTalk** org-synced approval cards, centralized audit trail, and **Java 25 / Spring Boot 4.2** integration |
| **Voice & Hardware Bridge** *(Plugin)* | Text/desktop first | Optional low-latency **WebRTC / ESP32-S3 voice & speaker-verification gate** for hands-free agent control |

> **Design Principle & Notice**: `hermes-agent-pro` is an independent community enterprise control plane built for [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) (not affiliated with Nous Research). It does **not** rewrite Hermes's core Python reasoning engine—it wraps isolated Hermes runtime instances behind a loosely coupled Java 25 control plane, preserving full compatibility with upstream releases.

---

## Architecture Overview

```mermaid
flowchart LR
    subgraph Clients["Enterprise Entrypoints"]
        Web["Vue 3.5 Admin & Workspace Console"]
        IM["Feishu / WeCom / DingTalk\n(Org Sync + Approval Cards)"]
        Voice["Optional Voice / ESP32 Bridge\n(WebRTC / WS + Speaker Gate)"]
    end

    subgraph ControlPlane["hermes-agent-pro (Java 25 + Spring Boot 4.2 + Spring AI 2.1)"]
        Auth["RBAC & Tenant Router\n(Sa-Token + SSO/LDAP)"]
        Guard["Pre-Flight Policy & Local ONNX Guard\n(Injection / Reversible PII / Tool Allowlist)"]
        Approval["High-Risk Action Approval Engine\n(Pause -> IM Card -> Resume/Deny)"]
        Ledger["Unified Model Gateway & Cost Ledger\n(Per-Tenant Quotas & Circuit Breaker)"]
        Pool["Isolated Runtime Pool Manager\n(Per-Tenant Hermes Container / Profile)"]
        Audit["Immutable Audit & Trace Store\n(MySQL 8.4 + Redis 7.4)"]
    end

    subgraph Upstream["Isolated Upstream Runtimes"]
        H1["Hermes v1.1 Profile A\n(Dept Finance)"]
        H2["Hermes v1.1 Profile B\n(Dept R&D)"]
        H3["Optional OpenClaw Adapter\n(Voice/Guard Plugin)"]
    end

    Web --> Auth
    IM --> Auth
    Voice --> Auth
    Auth --> Guard --> Approval --> Pool
    Pool --> H1 & H2 & H3
    H1 & H2 & H3 --> Ledger
    Guard & Approval & Ledger --> Audit
```

See [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) for isolation boundaries, protocol adapters, and database schema design.

---

## Core Capabilities

- **Multi-Tenant RBAC, Multi-Provider Memory Routing & Profile Catalog**
  - Three-tier role hierarchy (`Org Admin`, `Agent Builder`, `Member`) backed by Sa-Token and optional OIDC/LDAP sync.
  - Policy-driven multi-provider memory routing (`#24770`) by tenant, department, and sensitivity level (`PUBLIC` → `RESTRICTED`), injecting `X-Hermes-Memory-*` routing headers at both runtime and model-proxy gateways with Fail-Closed cross-zone denials.
  - Internal controlled Profile Catalog (`#178486`) enforcing approval workflows before publishing templates and preventing privilege, budget, or skill escalation on clone.
- **Real-Time Cost Ledger & Hard Circuit Breakers**
  - Unified OpenAI/Anthropic-compatible proxy intercepting runtime model traffic to attribute token usage and cost (USD/CNY) by tenant, department, user, and skill.
  - Automatic soft warnings and hard cutoffs to prevent runaway background agent loops.
- **Zero-GPU Local ONNX Safety Valve**
  - In-JVM ONNX Runtime with a pure-Java HuggingFace `tokenizer.json` engine (BPE / Unigram / WordPiece) and dynamic `config.json` `id2label` mapping. Defaults to the Apache-2.0 bilingual guardrail [`zzq980308/shield-onnx-bi`](https://huggingface.co/zzq980308/shield-onnx-bi) (`135.9 MB` INT8 ONNX, ~10.6ms P50 pure-CPU in JVM, 8K context) to catch direct/indirect prompt injections, MCP tool poisoning, and shell exfiltration with `1.28%` hard-benign DevOps FPR, alongside request-scoped reversible PII redaction.
- **Tiered Safety & Interactive IM Approval Gates**
  - Practical four-tier execution guard: routine prompts pass automatically, credential/exfiltration redlines hard-block in milliseconds, local sensitive actions ask only the operator inline (`SELF_CONFIRM`), irreversible org-critical actions route to manager Web/Feishu/WeCom approval with full task context, 5-minute auto-expiry, non-blocking chat, requester cancel, and optional 24h departmental exemption, while `v1.1.0` high-cost tools (video generation, multi-step Computer-Use, multi-machine SSH ops) enforce **single-use approval** (no 24h bypass) and **sliding hourly call quotas**.
- **Optional Voice & Hardware Bridge Plugin**
  - Pluggable low-latency voice front-end (WebRTC & ESP32-S3 compatible protocol) with speaker-verification gating for sensitive voice-triggered agent actions.

---

## Quick Start

### Option 1: 10-Second Single-Container Trial (Zero MySQL, Zero Redis)

Try Finance / R&D isolation, four-tier guard interception (including `v1.1.0` video/Computer-Use single-use approval), and `$0.01` budget circuit breaking with a single command using embedded H2 and an in-memory atomic budget counter:

```bash
docker run -p 8080:8080 -e SPRING_PROFILES_ACTIVE=standalone-demo ghcr.io/joey-zhou/hermes-agent-pro:latest
```

### Option 2: Full Stack via Docker Compose (MySQL 8.4 + Redis 7.4)

Pre-built images are published on GHCR (`ghcr.io/joey-zhou/hermes-agent-pro:latest`)—start in seconds without compiling Java or Node locally, or pass `--build` to compile from source (100% public Maven Central & npmjs dependencies).

```bash
# 1. Clone the repository
git clone https://github.com/joey-zhou/hermes-agent-pro.git
cd hermes-agent-pro

# 2. Configure environment variables
cp .env.example .env
# Edit .env as needed (upstream LLM keys, Feishu/WeCom webhooks, or optional ONNX/Voice toggles)

# 3. Instant start via pre-built GHCR image (zero-key local Finance & R&D sandbox)
docker compose up -d

# Or run with real upstream NousResearch/hermes-agent:v1.1.2 runtime containers (per-dept named volumes)
docker compose -f docker-compose.yml -f docker-compose.upstream.yml up -d

# Prefer building from local source? Append --build to either command above
```

Open `http://127.0.0.1:8080` (or the port set in `HERMES_PRO_PORT`). Built-in demo accounts (default password `Demo@2026`):
- `admin` (`ORG_ADMIN`) — manage profiles, budgets, approvals, guard policies, and dual-chamber workspace
- `fin_alice` (`MEMBER`, Finance) / `rnd_bob` (`MEMBER`, R&D) — locked to isolated department profiles

### Local ONNX Safety Guard (Apache-2.0, Zero-GPU)

Set `ONNX_GUARD_ENABLED=true` and `ONNX_GUARD_AUTO_DOWNLOAD=true` in `.env` (or pre-mount weights into `./models/shield-onnx-bi/`) to run in-JVM pure-CPU prompt-injection and MCP/Shell poisoning detection with [`zzq980308/shield-onnx-bi`](https://huggingface.co/zzq980308/shield-onnx-bi) (`135.9 MB` INT8 ONNX, ~10.6ms P50 pure-CPU, Apache-2.0). Any compatible HuggingFace ONNX sequence-classification repository (BPE, Unigram, or WordPiece) can be swapped in via `ONNX_GUARD_MODEL_REPO` / `ONNX_GUARD_MODEL_FILE`.

To run the local real-weight pure-CPU latency & bilingual detection benchmark after mounting weights:

```bash
./mvnw -B test -Dtest.excludedGroups=none -Dgroups=onnx-models
```

### Local Development Requirements

- **JDK 25** (Eclipse Temurin 25)
- **Maven 3.9+** (or included `./mvnw`)
- **Node.js 22+** & **pnpm 9+** (for `web/`)
- **Docker** (for MySQL 8.4, Redis 7.4, and isolated Hermes runtime containers)

---

## Roadmap

- [x] **M0 — Repository Scaffold & Architecture**: Maven/Spring Boot 4.2 skeleton, Vue 3.5 console scaffold, Docker Compose topology, and architecture spec.
- [x] **M1 — Control Plane Core & Profile Isolation**: Multi-tenant RBAC, isolated Hermes v1.0 runtime adapter, centralized OpenAI/Anthropic streaming proxy with Redis Lua hard budget limits, and immutable audit logs.
- [x] **M2 — Safety Guard, IM Approvals & Voice Bridge**: High-risk rules, reversible request-scoped PII redaction, in-JVM ONNX Runtime guard (pure-Java BPE/Unigram/WordPiece tokenizer + Apache-2.0 `zzq980308/shield-onnx-bi`), Feishu/WeCom interactive approval cards, approval queue UI, and optional ESP32-S3/WebRTC voice & OpenClaw adapter plugin.
- [x] **M2.5 / `v0.2.0` — Upstream `hermes-agent v1.1.0` & 10s Single-Container Demo**: Upgraded upstream overlay to `v1.1.0`, added SSE reconnect (`Last-Event-ID`) resilience, enforced single-use approvals & hourly quotas for `v1.1.0` high-cost tools (video generation, multi-step Computer-Use, multi-machine ops), added `v1.1.0` cost-guard config defaults (`goals.max_turns: 40`, `display.prompt_suggestions: false`), and shipped the zero-MySQL/zero-Redis `standalone-demo` profile.
- [x] **M2.8 / `v0.3.0` — Upstream `v1.1.2`, Multi-Provider Memory Routing & Profile Catalog**: Aligned runtime image/protocol to `nousresearch/hermes-agent:v1.1.2`, added policy-driven multi-provider memory routing with Fail-Closed cross-zone denial (`#24770`), shipped an approval-gated internal Profile Catalog blocking privilege escalation on clone (`#178486`), and added Vue 3 console views pre-seeded in `standalone-demo`.
- [ ] **M3 — Enterprise Extensions**: OIDC/SAML/LDAP directory sync, custom enterprise MCP registry governance, Kubernetes runtime driver, and high-availability deployment guides.

---

## Contributing

Issues, architecture feedback, and pull requests are welcome. Please keep upstream Hermes Agent runtime changes loosely coupled behind the adapter interfaces documented in [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md).

## License

Licensed under the [Apache License 2.0](./LICENSE). Copyright 2026 JoeyZhou.
