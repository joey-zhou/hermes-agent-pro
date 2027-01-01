<div align="center">

# hermes-agent-pro

**面向 [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) 的企业级 Java 多租户控制面、RBAC 权限治理、预算熔断、零显存本地 ONNX 安全护栏与企微/飞书/语音桥接服务端**

[English](./README.md) | [简体中文](./README_CN.md) | [架构设计](./docs/ARCHITECTURE.md) | [更新日志](./CHANGELOG.md)

[![CI](https://github.com/joey-zhou/hermes-agent-pro/actions/workflows/ci.yml/badge.svg)](https://github.com/joey-zhou/hermes-agent-pro/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](./LICENSE)
[![Java](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F.svg)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F.svg)](https://spring.io/projects/spring-ai)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D.svg)](https://vuejs.org/)
[![Status](https://img.shields.io/badge/Status-v0.3.0%20就绪-10B981.svg)](#路线图)

<br />

<img src="./docs/assets/demo.gif" alt="hermes-agent-pro 15 秒实录演示：双部门零串记忆、四档分级安全审批与 $0.01 预算硬熔断" width="100%" />

<sub>实录演示：财务部 ‖ 研发部 0% 跨部门记忆泄露 · 四档分级安全护栏与上下文审批 · $0.01 预算 HTTP 429 硬熔断与实时账本</sub>

</div>

---

## 为什么需要 `hermes-agent-pro`？

[`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent)（v1.1.2）提供了极具创造力的自进化个人智能体体验、视频导演/编辑、多机 SSH 控制、更快的多步 Computer-Use 与持久记忆。但其底层架构本质上围绕**单用户信任边界**设计。

当研发团队或企业希望在共享服务器上将 Hermes 推广给多部门使用时，会立即遇到生产级治理断层：

| 维度 | 上游 `hermes-agent` v1.1.2 | `hermes-agent-pro`（企业控制面） |
| :--- | :--- | :--- |
| **多租户与记忆路由** | 单 Memory Provider 槽位（`#24770`）及手工配置 `~/.hermes/profiles/` | 统一 **管理员 / 构建者 / 成员** 三层 RBAC，按部门与敏感等级动态路由至多后端记忆库（`PGVECTOR` / `QDRANT` / `REDIS_VEC` / `MEM0` / `HONCHO` / 本地）并 Fail-Closed 拦截越权跨区读取 |
| **模板分发治理** | 社区/手工分享 Profile（`#178486`） | **企业内部受控 Profile 目录**（草稿 / 待审批 / 已发布 / 已下架状态机），锁定工具档位、预算与护栏，成员仅可克隆已发布模板且不可提权 |
| **预算与成本治理** | 仅配置模型 API Key，缺少部门级硬上限（v1.1 默认调高 `goals.max_turns` 并开启下一句建议请求） | 实时**全渠道 Token 与费用账本**（支持人民币/美元），按部门/人员设置日、月预算硬熔断并默认收敛 v1.1 高消耗开关 |
| **安全防护与审批闸门** | 自主执行 Shell、文件、视频生成、Computer-Use 与多机命令 | **零 GPU 本地 ONNX 提示注入与可逆 PII 脱敏护栏（Apache-2.0，`135.9 MB` INT8 纯 CPU）** + **四档实用分级治理**（红线硬拦、局部敏感本人确认、v1.1 高费用工具单次审批与小时限额、不可逆高危上下文审批） |
| **国内企业 IM 与 Java 生态** | 偏向个人机器人接入（`hermes gateway setup`） | 原生适配**企业微信 / 飞书 / 钉钉**组织架构路由与审批卡片、全量审计日志，以及 **Java 25 / Spring Boot 4.2** 企业内网集成 |
| **语音与硬件桥接** *(可选插件)* | 以桌面/文字交互为主 | 可选低时延 **WebRTC / ESP32-S3 语音入口与声纹安全门禁**，支持免提语音调度并拦截高危命令 |

> **架构原则与声明**：`hermes-agent-pro` 是面向 [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) 的独立社区企业级控制面项目（与 Nous Research 官方无隶属关系）。本项目**不重写** Hermes 的 Python 核心推理循环，而是通过松耦合的 Java 25 控制面编排隔离实例，确保与上游版本长期兼容。

---

## 总体架构

```mermaid
flowchart LR
    subgraph Clients["企业多端入口"]
        Web["Vue 3.5 企业治理与工作台"]
        IM["飞书 / 企业微信 / 钉钉\n（组织路由 + 审批卡片）"]
        Voice["可选语音 / ESP32 桥接插件\n（WebRTC / WS + 声纹门禁）"]
    end

    subgraph ControlPlane["hermes-agent-pro (Java 25 + Spring Boot 4.2 + Spring AI 2.1)"]
        Auth["RBAC 与多租户路由\n（Sa-Token + SSO/LDAP）"]
        Guard["前置策略与本地 ONNX 护栏\n（提示注入 / 可逆 PII / 工具白名单）"]
        Approval["高危动作人工审批引擎\n（挂起 -> IM 卡片 -> 放行/驳回）"]
        Ledger["统一模型代理与费用账本\n（租户配额与硬熔断）"]
        Pool["隔离实例调度池\n（按租户编排 Hermes 容器/Profile）"]
        Audit["不可篡改审计与追踪库\n（MySQL 8.4 + Redis 7.4）"]
    end

    subgraph Upstream["隔离的上游运行实例"]
        H1["Hermes v1.1 实例 A\n（财务部隔离区）"]
        H2["Hermes v1.1 实例 B\n（研发部隔离区）"]
        H3["可选 OpenClaw 适配插件\n（语音/安全门禁桥接）"]
    end

    Web --> Auth
    IM --> Auth
    Voice --> Auth
    Auth --> Guard --> Approval --> Pool
    Pool --> H1 & H2 & H3
    H1 & H2 & H3 --> Ledger
    Guard & Approval & Ledger --> Audit
```

详细隔离边界、协议适配规范与数据库设计请参阅 [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md)。

---

## 核心能力

- **多租户 RBAC、多 Provider 记忆路由与受控 Profile 目录**
  - 基于 Sa-Token 构建 `组织管理员 / Agent 构建者 / 普通成员` 三层角色模型。
  - 按租户 / 部门 / 数据敏感等级路由至独立记忆后端与命名空间（响应 `#24770`），在运行时与模型代理网关自动注入 `X-Hermes-Memory-*` 路由头与审计记录，越权跨区读取默认 Fail-Closed（HTTP 403）拒绝。
  - 企业内部受控 Profile 模板目录（响应 `#178486`），支持审批上架/下架闭环，成员仅可从已发布目录克隆模板，严禁私自扩权或突破预算上限。
- **实时费用账本与硬预算熔断**
  - 内置兼容 OpenAI / Anthropic 协议的集中式模型代理，接管所有 Hermes 实例的模型流量，精确统计各部门、成员与技能的 Token 消耗并自动触发软告警与硬熔断。
- **纯 CPU 本地 ONNX 安全阀（零显存依赖）**
  - 进程内集成 ONNX Runtime 与纯 Java HuggingFace `tokenizer.json` 引擎（兼容 BPE / Unigram / WordPiece 与动态 `config.json` 标签解析），默认对接 Apache-2.0 中英双语护栏模型 [`zzq980308/shield-onnx-bi`](https://huggingface.co/zzq980308/shield-onnx-bi)（`135.9 MB` INT8 量化权重，JVM 纯 CPU 实测 P50 约 `10.6ms`，8K 长窗），在消息、外部文档、Shell 与 MCP 返回进入 Agent 前精准拦截提示注入与工具投毒（高危合法运维误杀 `1.28%`），并支持请求级可逆 PII 脱敏还原。
- **实用四档分级防护与飞书 / 企微审批卡片**
  - 常规操作无感放行；读私钥/`.env`/凭据外传等红线毫秒级硬拦；局部敏感删除由本人对话内一键确认不打扰上级；删库/停机等不可逆高危进入 Web/飞书/企微审批并附带任务背景、5 分钟自动过期、不阻塞会话、随时撤回与部门 24h 同类免审；针对 `v1.1.0` 视频生成、多步 Computer-Use 与多机 SSH 控制等高费用工具，强制**单次审批（禁止 24h 免审）**并内置**滑动小时调用限额**。
- **可选低时延语音与硬件插件**
  - 可插拔 WebRTC / ESP32-S3 语音接入网关，结合说话人声纹校验保护高危语音指令执行。

---

## 快速开始

### 方式一：10 秒单容器零依赖体验（零 MySQL / 零 Redis）

内置 H2 内存库与内存原子预算器，一条命令即可直接体验 Finance / R&D 双部门零串记忆、四档护栏拦截（含 `v1.1.0` 视频/Computer-Use 单次审批）与 `$0.01` 预算硬熔断：

```bash
docker run -p 8080:8080 -e SPRING_PROFILES_ACTIVE=standalone-demo ghcr.io/joey-zhou/hermes-agent-pro:latest
```

### 方式二：Docker Compose 全栈部署（MySQL 8.4 + Redis 7.4）

控制面已发布公开预构建镜像 `ghcr.io/joey-zhou/hermes-agent-pro:latest`，默认直接拉取秒级启动，无需本地编译 Java / Node；如需从源码构建（100% 公开 Maven Central 与 npm 依赖），追加 `--build` 即可。

```bash
# 1. 克隆仓库
git clone https://github.com/joey-zhou/hermes-agent-pro.git
cd hermes-agent-pro

# 2. 准备环境变量配置
cp .env.example .env
# 按需配置上游模型 Key、飞书/企业微信 Webhook 及可选 ONNX/语音开关

# 3. 免编译一键启动控制面与 Finance / R&D 隔离实例（默认零密钥内置沙盒）
docker compose up -d

# 或切换为真实上游 NousResearch/hermes-agent:v1.1.2 容器镜像（按部门独立命名卷）
docker compose -f docker-compose.yml -f docker-compose.upstream.yml up -d

# 如需本地源码编译，在上述命令末尾追加 --build 即可
```

启动后访问 `http://127.0.0.1:8080`（或 `.env` 中 `HERMES_PRO_PORT` 指定端口）。默认演示账号（密码 `Demo@2026`）：
- `admin`（`ORG_ADMIN`）：管理实例池、部门预算、高危审批队列、护栏策略与双部门工作区
- `fin_alice`（`MEMBER`，财务部）/ `rnd_bob`（`MEMBER`，研发部）：锁定访问各自部门专属隔离实例

### 本地 ONNX 安全护栏（Apache-2.0，零显存纯 CPU）

在 `.env` 中设置 `ONNX_GUARD_ENABLED=true` 与 `ONNX_GUARD_AUTO_DOWNLOAD=true`（或预先将权重挂载至 `./models/shield-onnx-bi/`），即可启用默认 Apache-2.0 中英双语模型 [`zzq980308/shield-onnx-bi`](https://huggingface.co/zzq980308/shield-onnx-bi)（`135.9 MB` INT8 权重，纯 CPU ~10.6ms）执行进程内提示注入与 MCP/Shell 投毒检测；也支持通过 `ONNX_GUARD_MODEL_REPO` / `ONNX_GUARD_MODEL_FILE` 热替换任意兼容的 HuggingFace ONNX 分类模型。

挂载权重后可执行本地真权重纯 CPU 延迟与中英文对抗基准测试：

```bash
./mvnw -B test -Dtest.excludedGroups=none -Dgroups=onnx-models
```

### 本地开发环境要求

- **JDK 25**（推荐 Eclipse Temurin 25）
- **Maven 3.9+**（或使用内置 `./mvnw`）
- **Node.js 22+** 与 **pnpm 9+**（用于 `web/` 前端控制台）
- **Docker**（用于 MySQL 8.4、Redis 7.4 及隔离的 Hermes 运行容器）

---

## 路线图

- [x] **M0 — 仓库骨架与架构规范**：Maven / Spring Boot 4.2 工程骨架、Vue 3.5 控制台骨架、Docker Compose 模板与架构文档。
- [x] **M1 — 控制面核心与隔离实例池**：多租户 RBAC、隔离 Hermes v1.0 适配器、统一 OpenAI/Anthropic 流式代理与 Redis Lua 硬预算熔断、审计日志落库。
- [x] **M2 — 安全护栏、企业 IM 审批与语音插件**：前置高危规则、请求级可逆 PII 脱敏还原、进程内 ONNX 护栏（纯 Java BPE/Unigram/WordPiece 分词器 + Apache-2.0 `zzq980308/shield-onnx-bi`）、飞书/企业微信交互式审批卡片、审批队列管理台及可选语音/ESP32-S3 与 OpenClaw 适配插件。
- [x] **M2.5 / `v0.2.0` — 适配上游 `hermes-agent v1.1.0` 与 10 秒单容器试玩**：升级上游编排至 `v1.1.0`，增强 SSE 断线重连（`Last-Event-ID`），在四档护栏中新增 `v1.1.0` 高费用工具（视频生成、多步 Computer-Use、多机 SSH 控制）单次审批与小时调用限额模板，收敛 v1.1 高消耗默认配置（`goals.max_turns: 40`、`display.prompt_suggestions: false`），并新增零 MySQL/零 Redis 的 `standalone-demo` Profile。
- [x] **M2.8 / `v0.3.0` — 对齐上游 `v1.1.2`、多 Provider 记忆路由与受控 Profile 目录**：默认镜像与协议升级至 `nousresearch/hermes-agent:v1.1.2`，新增支持 Fail-Closed 跨区拦截的多 Provider 记忆路由（`#24770`）、带审批状态机与防提权校验的企业内部 Profile 目录（`#178486`），并在 Vue 3 控制台与 `standalone-demo` 中预置开箱演示视图与数据。
- [ ] **M3 — 企业高阶扩展**：OIDC/SAML/LDAP 目录同步、企业私有 MCP 注册表治理、Kubernetes 运行时驱动与高可用部署文档。

---

## 参与贡献

欢迎提交 Issue、架构建议与 Pull Request。请保持与上游 Hermes Agent 的松耦合适配边界，遵循 [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) 中的分层约束。

## 开源许可

本项目采用 [Apache License 2.0](./LICENSE) 开源许可协议。Copyright 2026 JoeyZhou.
