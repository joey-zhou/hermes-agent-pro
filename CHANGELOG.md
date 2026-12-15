# Changelog

All notable changes to `hermes-agent-pro` will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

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
  - Zero-GPU in-JVM ONNX Runtime (`joey-zhou/shield-onnx-bi`, Apache-2.0) with pure-Java WordPiece `tokenizer.json` loading and Fail-Closed fallback;
  - Deterministic four-tier execution classification (`ALLOW` / `BLOCK` redline / `SELF_CONFIRM` local sensitive / `REQUIRE_APPROVAL` org-critical) plus hidden Unicode Tag stripping;
  - Request-scoped reversible PII masking and restoration (phone, email, ID card, bank card, API secrets) so raw PII never persists into isolated profile volumes.
- **Contextual Web, Feishu & WeCom Approvals**:
  - Inline requester self-confirmation (`cfm_*`) for local sensitive commands without bothering managers;
  - Manager approval tickets (`apr_*`) carrying conversation `taskContext`, configurable 5-minute auto-expiry, non-blocking chat, requester cancel/withdraw, and optional 24h departmental same-category exemption;
  - Feishu event/card-action callbacks and WeCom SHA-1 signature-verified webhooks with instant post-approval execution resume.
- **Optional Voice & ESP32-S3 Hardware Bridge Plugin**: Feature-flagged (`hermes.voice.enabled=true`) WebSocket/REST bridge with Clean-Room Apache-2.0 speaker verification double-gate and `ExternalAgentAdapter` SPI (OpenClaw Gateway compatible).
- **Vue 3.5 Enterprise Console & One-Command Docker Compose**: Self-contained Maven Central + npmjs build, Flyway MySQL 8.4 migrations, dual-chamber Finance/R&D workspace, approval queue, budget ledger, profile pool, and append-only audit logs.
