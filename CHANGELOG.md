# Changelog

All notable changes to `hermes-agent-pro` will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.3.0] - 2027-01-01

### Added
- **Multi-Provider Memory Routing Policy (`io.github.joeyzhou.hermes.memory`, addressing upstream `#24770`)**: Added Flyway `V2` table `hms_memory_routing_policy` and `MemoryRoutingService` / `/api/memory-routes` to route conversations by `(tenant, dept, sensitivityLevel)` across independent memory backends (`HERMES_LOCAL`, `PGVECTOR`, `QDRANT`, `REDIS_VEC`, `MEM0`, `HONCHO`) and isolated namespaces. Injects `X-Hermes-Memory-Provider`, `X-Hermes-Memory-Namespace`, `X-Hermes-Memory-Policy`, and `X-Hermes-Data-Sensitivity` headers through both `HttpHermesRuntimeAdapter` and `ModelProxyService`, records audit trails, and enforces **Fail-Closed** (`HTTP 403`) on unrouted high-sensitivity requests or unauthorized cross-zone reads.
- **Internal Controlled Profile Catalog (`io.github.joeyzhou.hermes.catalog`, addressing upstream `#178486`)**: Added Flyway `V2` table `hms_profile_catalog_item` and `ProfileCatalogService` / `/api/catalog/profiles` with a strict `DRAFT -> PENDING_REVIEW -> PUBLISHED -> DEPRECATED` state machine. Administrators review and publish standardized templates with locked tool tiers, budget ceilings, guard strictness, sensitivity levels, and skill/MCP allowlists; members can browse and clone **only `PUBLISHED` templates** and cannot escalate privileges or budgets during clone.
- **Vue 3 Console Views & `standalone-demo` Seed Data**: Added `/memory-routes` (with interactive route simulation and Fail-Closed preview) and `/catalog` (lifecycle governance and template clone modal) views, backed by idempotent V2 sample policies and templates ready out of the box in `standalone-demo` H2 mode.

### Changed
- **Upstream `NousResearch/hermes-agent v1.1.2` Alignment**: Upgraded default runtime images in `docker-compose.yml`, `docker-compose.upstream.yml`, `.env.example`, `application.yml`, and `HermesProperties` to `nousresearch/hermes-agent:v1.1.2`, bumped runtime protocol to `hermes-v1.1.2` (`hermes-v1.1.2-demo` in standalone demo), and added `memory.multi_provider_routing: true` and `memory.sensitivity_level` to generated profile `config.yaml`.

## [0.2.0] - 2026-12-24

### Added
- **Upstream `NousResearch/hermes-agent v1.1.0` Alignment**: Upgraded default runtime images in `docker-compose.yml`, `docker-compose.upstream.yml`, `.env.example`, and `application.yml` to `nousresearch/hermes-agent:v1.1.0`, bumped runtime protocol to `hermes-v1.1`, and added enterprise cost-guard defaults (`goals.max_turns: 40`, `display.prompt_suggestions: false`) to generated profile `config.yaml`.
- **SSE Stream Reconnect Resilience (`HttpHermesRuntimeAdapter`)**: Added bounded exponential-backoff retry on transient stream drops and `502`/`503`/`504` gateway responses with standard `Last-Event-ID` forwarding, while preserving immediate non-retryable passthrough on `HTTP 429` budget cutoffs and client disconnects.
- **`v1.1.0` High-Cost Tool Guard Policies (`HighRiskRuleEngine`, `ApprovalService`, `WorkspaceChatService`)**: Added `media.video_generation` (3/hr), `computer_use.multi_step` (10/hr), and `remote.multi_machine` (5/hr) policy templates requiring **single-use manager approval** (exemptions rejected) with sliding 1-hour departmental call quotas (`HTTP 429 HIGH_COST_QUOTA_EXCEEDED`), exposed via `GET /api/guard/status`.
- **10-Second Zero-MySQL / Zero-Redis Trial Profile (`standalone-demo`)**: Added `application-standalone-demo.yml` (embedded H2 in MySQL mode with Flyway migrations and Redis auto-configuration excluded), `InMemoryBudgetCounterStore`, and `StandaloneDemoRuntimeAdapter` so `docker run -p 8080:8080 -e SPRING_PROFILES_ACTIVE=standalone-demo ghcr.io/joey-zhou/hermes-agent-pro:latest` boots directly into isolated Finance/R&D chat, four-tier guard interception, and live budget circuit breaking.

### Changed
- **H2 Runtime Packaging**: Changed `com.h2database:h2` scope from `test` to `runtime` in `pom.xml` to power the `standalone-demo` single-container profile without altering the default MySQL + Redis production profile.
- **README & Badges**: Updated bilingual READMEs to `v0.2.0` / upstream `v1.1.0` and placed the 1-line `docker run` trial command first in Quick Start.

## [0.1.3] - 2026-12-21

### Added
- **Default Apache-2.0 Bilingual Guardrail (`zzq980308/shield-onnx-bi`)**: Switched the default zero-GPU in-JVM ONNX guard to the Apache-2.0 bilingual guardrail [`zzq980308/shield-onnx-bi`](https://huggingface.co/zzq980308/shield-onnx-bi) (`135.9 MB` INT8 ONNX, ~10.6–14.9 ms pure-CPU P50, 8K context, `1.28%` hard-benign DevOps FPR) with `ONNX_GUARD_MAX_SEQ_LENGTH=1024`.
- **30-Second Zero-Build GHCR Quickstart**: Added `image: ${HERMES_PRO_IMAGE:-ghcr.io/joey-zhou/hermes-agent-pro:latest}` alongside `build:` in `docker-compose.yml` so users can start directly from pre-built public GHCR images (`docker compose up -d`) or append `--build` to compile from source.

### Fixed
- **Upstream `nousresearch/hermes-agent:v1.0.8` Compatibility**: Updated default upstream runtime image to `v1.0.8`, added POSIX shared-volume write permissions in `ProfilePoolManager` so non-root `uid 1000` Hermes containers cleanly sync bundled skills without `EACCES`, and switched `docker-compose.upstream.yml` `./models:/app/models` to read-write so in-container `ONNX_GUARD_AUTO_DOWNLOAD=true` succeeds.
- **Canonical SPDX License Detection**: Replaced `LICENSE` with the verbatim standard Apache License 2.0 text so GitHub API detects `spdx_id: Apache-2.0`.

## [0.1.2] - 2026-12-16

### Added
- **Pure-Java HuggingFace `tokenizer.json` Engine (`HuggingFaceJsonTokenizer`)**: Replaced the WordPiece-only loader with a zero-native-dependency pure-Java tokenizer supporting **BPE** (packed integer merge-rank tables, `Metaspace`, `ByteLevel`, UTF-8 `<0xXX>` byte fallback, and `TemplateProcessing`), **Unigram** (Viterbi DP), and **WordPiece**.
- **Real Apache-2.0 ONNX Guard Integration (`patronus-studio/wolf-defender-prompt-injection-edge`)**: Defaulted the in-JVM ONNX guard to the live Apache-2.0 multilingual `60.8 MB` x86 quantized model (`onnx/int8_int4_embeddings_x86_weight_only/model.onnx`, ~20ms pure-CPU in Linux containers), with dynamic `config.json` `id2label` risk-class resolution, multi-class numerically stable softmax, atomic `.part` auto-download for nested repo paths, live UI toggle in `ProfilesView`, and `@Tag("onnx-models")` local benchmark coverage excluded from CI by default.

### Changed
- **Four-Tier ONNX Score Alignment**: High-confidence ONNX prompt-injection scores (`>= blockThreshold`) now hard-block (`BLOCK`) directly even in default `REQUIRE_APPROVAL` mode, reserving manager approval for borderline risk scores (`approvalThreshold..blockThreshold`).
- **Docker Model Mount & Git Hygiene**: Exposed `ONNX_GUARD_MODEL_FILE` / `ONNX_GUARD_TOKENIZER_FILE` in `docker-compose.yml` and `.env.example`, enabled read-write `./models:/app/models` for in-container auto-download, and hardened `.gitignore` to exclude nested `models/*` weight subdirectories.

## [0.1.1] - 2026-12-15

### Fixed
- **Spring Boot 4.2 Streaming Proxy Compatibility**: Explicitly declared `ResponseEntity<StreamingResponseBody>` on `/proxy/v1/chat/completions` and `/proxy/v1/messages` so Spring MVC 7.1 dispatches SSE streaming via `StreamingResponseBodyReturnValueHandler` when upstream `NousResearch/hermes-agent:v1.0.0` sends `stream: true`.
- **Upstream Hermes v1.0.0 Protocol Alignment**: Added `API_SERVER_HOST=0.0.0.0`, `provider: custom` + `api_mode: chat_completions` in materialized `config.yaml`, `X-Hermes-Session-Id` / `X-Hermes-Session-Key` session headers, `GET /proxy/v1/models`, `x-should-retry: false` on `HTTP 429` budget cutoffs, clean extraction of wrapped upstream rate-limit messages, and `404` mapping for `NoResourceFoundException`.

### Added
- **`docker-compose.upstream.yml` Overlay**: One-command Compose overlay to run real upstream `nousresearch/hermes-agent:v1.0.0` containers per department with isolated named Docker volumes (preserving native AF_UNIX `gateway.sock` and SQLite WAL across Windows, macOS, and Linux) and control-plane startup healthchecks.

## [0.1.0] - 2026-12-10

### Added
- **Multi-Tenant RBAC & Profile Isolation**: Three-tier Sa-Token role hierarchy (`ORG_ADMIN` / `BUILDER` / `MEMBER`), per-department isolated Hermes runtime profiles (`PROCESS_PROFILE` and `DOCKER_CONTAINER` modes), encrypted runtime credentials, and strict zero-cross-tenant memory boundaries.
- **Unified Model Proxy & Hard Budget Circuit Breaker**: OpenAI (`/proxy/v1/chat/completions`) and Anthropic (`/proxy/v1/messages`) streaming proxy powered by JDK 25 virtual threads, micro-USD atomic Redis Lua budget counters, USD/CNY ledger tracking, and instant HTTP `429` hard circuit breaking.
- **Four-Tier Safety Guard & Reversible PII Redaction**:
  - Zero-GPU in-JVM ONNX Runtime (`zzq980308/shield-onnx-bi`, Apache-2.0) with pure-Java WordPiece `tokenizer.json` loading and Fail-Closed fallback;
  - Deterministic four-tier execution classification (`ALLOW` / `BLOCK` redline / `SELF_CONFIRM` local sensitive / `REQUIRE_APPROVAL` org-critical) plus hidden Unicode Tag stripping;
  - Request-scoped reversible PII masking and restoration (phone, email, ID card, bank card, API secrets) so raw PII never persists into isolated profile volumes.
- **Contextual Web, Feishu & WeCom Approvals**:
  - Inline requester self-confirmation (`cfm_*`) for local sensitive commands without bothering managers;
  - Manager approval tickets (`apr_*`) carrying conversation `taskContext`, configurable 5-minute auto-expiry, non-blocking chat, requester cancel/withdraw, and optional 24h departmental same-category exemption;
  - Feishu event/card-action callbacks and WeCom SHA-1 signature-verified webhooks with instant post-approval execution resume.
- **Optional Voice & ESP32-S3 Hardware Bridge Plugin**: Feature-flagged (`hermes.voice.enabled=true`) WebSocket/REST bridge with Clean-Room Apache-2.0 speaker verification double-gate and `ExternalAgentAdapter` SPI (OpenClaw Gateway compatible).
- **Vue 3.5 Enterprise Console & One-Command Docker Compose**: Self-contained Maven Central + npmjs build, Flyway MySQL 8.4 migrations, dual-chamber Finance/R&D workspace, approval queue, budget ledger, profile pool, and append-only audit logs.
