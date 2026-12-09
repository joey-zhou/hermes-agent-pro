<div align="center">

# hermes-agent-pro

**面向 [`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent) 的企业级 Java 多租户控制面、RBAC 权限治理、预算熔断、零显存本地 ONNX 安全护栏与企微/飞书/语音桥接服务端**

[English](./README.md) | [简体中文](./README_CN.md) | [架构设计](./docs/ARCHITECTURE.md)

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](./LICENSE)
[![Java](https://img.shields.io/badge/Java-25-orange.svg)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6DB33F.svg)](https://spring.io/projects/spring-boot)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-2.1-6DB33F.svg)](https://spring.io/projects/spring-ai)
[![Vue](https://img.shields.io/badge/Vue-3.5-4FC08D.svg)](https://vuejs.org/)
[![Status](https://img.shields.io/badge/Status-开发中-yellow.svg)](#路线图)

</div>

---

## 为什么需要 `hermes-agent-pro`？

[`NousResearch/hermes-agent`](https://github.com/NousResearch/hermes-agent)（v1.0.0 "Olympus"）提供了极具创造力的自进化个人智能体体验、持久记忆与多渠道网关。但其底层架构本质上围绕**单用户信任边界**设计。

当研发团队或企业希望在共享服务器上将 Hermes 推广给多部门使用时，会立即遇到四大生产级治理断层：

| 维度 | 上游 `hermes-agent` v1.0.0 | `hermes-agent-pro`（企业控制面） |
| :--- | :--- | :--- |
| **多租户与记忆隔离** | 单用户后端或手工配置静态 `~/.hermes/profiles/` | 统一 **管理员 / 构建者 / 成员** 三层 RBAC，按租户与部门实现容器/Profile 级记忆、工作区与加密凭据强隔离 |
| **预算与成本治理** | 仅配置模型 API Key，缺少部门级硬上限 | 实时**全渠道 Token 与费用账本**（支持人民币/美元），支持按部门/人员设置日、月预算硬熔断，杜绝后台循环烧爆账单 |
| **安全防护与审批闸门** | 自主执行 Shell、文件与 MCP 工具 | **零 GPU 本地 ONNX 提示注入与 PII 脱敏护栏（纯 CPU `<15ms`）** + 高危工具执行**人工交互式审批暂停/放行** |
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
        H1["Hermes v1.0 实例 A\n（财务部隔离区）"]
        H2["Hermes v1.0 实例 B\n（研发部隔离区）"]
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

## 规划特性

- **多租户 RBAC 与零串记忆隔离**
  - 基于 Sa-Token 构建 `组织管理员 / Agent 构建者 / 普通成员` 三层角色模型，支持按部门隔离记忆目录、Skills 白名单与凭据密文。
- **实时费用账本与硬预算熔断**
  - 内置兼容 OpenAI / Anthropic 协议的集中式模型代理，接管所有 Hermes 实例的模型流量，精确统计各部门、成员与技能的 Token 消耗并自动触发软告警与硬熔断。
- **纯 CPU 本地 ONNX 安全阀（零显存依赖）**
  - 进程内集成 ONNX Runtime（`<120MB` INT8 量化模型，纯 CPU 推理 `<15ms`），在消息、外部文档与 MCP 返回进入 Agent 前拦截间接提示注入，并支持请求级可逆 PII 脱敏还原。
- **飞书 / 企业微信 / 钉钉手机端审批卡片**
  - 当 Agent 尝试执行高危 Shell、数据库写入或外联网络调用时自动挂起，向管理员手机端推送交互式审批卡片，一键放行或驳回并写入全量审计轨迹。
- **可选低时延语音与硬件插件**
  - 可插拔 WebRTC / ESP32-S3 语音接入网关，结合说话人声纹校验保护高危语音指令执行。

---

## 快速开始（Docker Compose）

> **说明**：当前仓库处于初始化骨架阶段（`v0.1.0-SNAPSHOT`），所有依赖均来自公开 Maven Central 与 npm 仓库，单仓完全自包含、`git clone` 后可直接构建运行。核心后端与前端模块正按[路线图](#路线图)逐步落地。

```bash
# 1. 克隆仓库
git clone https://github.com/joey-zhou/hermes-agent-pro.git
cd hermes-agent-pro

# 2. 准备环境变量配置
cp .env.example .env
# 按需编辑 .env 中的数据库密码、JWT 密钥及可选企业 IM 配置

# 3. 校验编排配置
docker compose config

# 4. 构建并启动（Milestone 1 完成后可用）
docker compose up -d
```

### 本地开发环境要求

- **JDK 25**（推荐 Eclipse Temurin 25）
- **Maven 3.9+**
- **Node.js 22+** 与 **pnpm 9+**（用于 `web/` 前端控制台）
- **Docker**（用于 MySQL 8.4、Redis 7.4 及隔离的 Hermes 运行容器）

---

## 路线图

- [x] **M0 — 仓库骨架与架构规范**：Maven / Spring Boot 4.2 工程骨架、Vue 3.5 控制台占位、Docker Compose 模板与架构文档。
- [ ] **M1 — 控制面核心与隔离实例池**：多租户 RBAC、隔离 Hermes v1.0 适配器、统一模型代理与硬预算熔断、审计日志落库。
- [ ] **M2 — 安全护栏、企业 IM 审批与语音插件**：纯 CPU ONNX 防注入模块、飞书/企业微信审批卡片闭环、Vue 3.5 管理台与可选语音/ESP32-S3 桥接插件。
- [ ] **M3 — 企业高阶扩展**：OIDC/SAML/LDAP 目录同步、企业私有 MCP 注册表治理、Kubernetes 运行时驱动与高可用部署文档。

---

## 参与贡献

欢迎提交 Issue、架构建议与 Pull Request。请保持与上游 Hermes Agent 的松耦合适配边界，遵循 [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) 中的分层约束。

## 开源许可

本项目采用 [Apache License 2.0](./LICENSE) 开源许可协议。Copyright 2026 JoeyZhou.
