<div align="center">

# InterviewReplay

<p>
  <a href="https://github.com/TomorrowlandD/InterviewReplay/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/TomorrowlandD/InterviewReplay/ci.yml?branch=main&label=CI&style=flat-square" alt="CI" /></a>
  <img src="https://img.shields.io/badge/Java-21-ED8B00?style=flat-square" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-3.4.13-6DB33F?style=flat-square" alt="Spring Boot 3.4.13" />
  <img src="https://img.shields.io/badge/Vue-3-4FC08D?style=flat-square" alt="Vue 3" />
  <img src="https://img.shields.io/badge/MySQL-8-4479A1?style=flat-square" alt="MySQL 8" />
  <img src="https://img.shields.io/badge/Redis-7-DC382D?style=flat-square" alt="Redis 7" />
  <img src="https://img.shields.io/badge/RocketMQ-5.3.1-D77310?style=flat-square" alt="RocketMQ 5.3.1" />
  <img src="https://img.shields.io/badge/License-MIT-007EC6?style=flat-square" alt="License MIT" />
</p>

<p>
  <strong>简体中文</strong> | <a href="README_EN.md">English</a>
</p>

**面向求职与推免面试的 AI 结构化复盘与个人知识沉淀平台**

将几十分钟的面试录音转化为**可精准回听、可人工校对、可结构化复盘、可一键导出 Markdown** 的个人面试档案。

✨ **[在线体验 Demo](https://tomorrowlandd.github.io/demos/interview-replay/#/)** · 内置演示数据，无需注册或配置 API Key

</div>

---

面向求职与推免面试场景，上传录音后，系统自动完成音频转码、多人语音转写与说话人分离、AI 初步校对，并停留在人工审阅态；用户可在详情页通过**音频 ↔ 逐字稿**双向联动回听并人工精校，随后按需**独立或并行**触发**结构化问答提取**与**智能摘要生成**——前者聚焦单题微观精修，后者提供整场宏观导航，共同支持**音文锚点精准回听**、人工修订保护与一键导出标准 Markdown 文档。

## 项目预览

**1. 面试复盘详情页 · 问答复盘（双栏音文联动 + 底部悬浮播放器）**

![面试复盘详情页（问答复盘）](assets/preview-detail.webp)

**2. 面试复盘详情页 · 智能摘要（宏观概览、核心议题与章节时间线）**

![面试复盘详情页（智能摘要）](assets/preview-summary.webp)

**3. 面试档案列表页（三场景色标、二级筛选与分页管理）**

![面试档案列表页](assets/preview-list.webp)

**4. 三场景快捷建档与大文件分片直传弹窗**

![三场景快捷新建面试弹窗](assets/preview-create.webp)

> 本地可通过 `http://127.0.0.1:5173/?demo` 无需启动后端与中间件即可体验前端交互。

---

## 核心功能与工程设计

面试长音频处理天然是**大文件上传、长耗时异步执行、外部 AI 调用成本敏感、人工复盘资产不可丢失**的典型场景。InterviewReplay 围绕这四个痛点设计了四层核心能力：

### 📝 半自动结构化复盘工作流

> 坚持「强信息整理，弱智能评价」，由 AI 产出高效初稿，把最终修订权与复盘资产留给用户。

- **多场景面试复盘** — 支持求职面试、推免学院面与推免导师面三类场景建模，提供场景化二级筛选与分页、原位批量管理、多人语音转写、说话人分离、人工角色映射、场景化问答提取与智能摘要。
- **两阶段半自动流程** — 上传后自动执行 `转码 → ASR 转写 → AI 初步校对` 并停在人工审阅态，用户按需人工精校后再独立触发问答提取或智能摘要，避免源文误差直接放大到分析结果。
- **智能摘要与结构化问答互补** — 智能摘要从宏观视角产出「面试总结、按对话阶段动态划分的章节时间轴、跨时间核心考察内容、后续关注事项（明确事项与带原文依据的复习线索）」，与结构化问答形成「宏观导航 + 微观精修」互补，且与个人手写复盘笔记职责独立。
- **人工资产保护与原子替换** — LLM 纠错不覆盖人工修改过的逐字稿；重新提取问答或重新生成摘要期间旧结果与笔记保持可读，新结果校验通过后原子替换，失败时完好保留原有成果，人工修订内容受覆盖确认保护。
- **音文联动与一键导出** — 问答条目、摘要章节及复习线索均基于段落锚点精准映射音频时间戳，点击即可跳转原声并高亮逐字稿；支持一键将智能摘要、个人笔记与结构化问答导出为 Markdown，并支持彻底清理关联文本与私有 OSS 对象。

### ☁️ 大文件可靠直传链路

> 让大体积录音绕过应用服务器直传对象存储，弱网中断可续传、单片失败可重试。

- **分片直传私有 OSS** — 后端按分片签发短时效预签名 URL（默认 5 MB 分片、最大支持 2 GB），前端通过 Web Worker 计算文件摘要并直传阿里云 OSS，降低应用服务器带宽与内存占用。
- **断点续传与单片重试** — 上传会话状态持久化于 MySQL，页面刷新或网络中断后仅续传未完成分片，单片失败可独立重试。
- **上传合并异常恢复** — 针对分片合并阶段因服务异常中断的会话，支持自动核对 OSS 状态并完成收尾或安全回滚。

### ⚡ 异步削峰与内容级去重

> 业务请求提交即返回，长短耗时任务异步解耦，支持相同音频的解析结果复用。

- **双模式异步派发与故障隔离** — 默认支持轻量级本地有界线程池（仅需 MySQL 即可运行）；开启 RocketMQ 模式后，通过双 Topic 实现长短任务隔离，并配套发送补偿与死信队列兜底。智能摘要复用同一套异步任务调度、限流容错与恢复基础设施，同时保持独立状态管理与故障隔离，与结构化问答并行执行、互不影响。
- **任务状态机与并发控制** — 基于数据库 CAS 实现任务状态安全流转，保证并发提交与重试场景下状态一致。
- **内容级去重与三级产物复用** — 基于 MD5 与 Redisson 实现录音去重，按解析配置择优复用已有产物，避免重复转码、语音转写与大模型调用，降低计算与 API 成本。

### 🛡️ 限流容错与阶段级断点恢复

> 保护系统入口与外部 API 配额预算，服务异常或重启时从最近成功阶段续跑。

- **双层令牌桶限流** — 基于 Redis + Lua 实现原子令牌桶，分别对高频写接口入口与外部 ASR/LLM 调用出口施加限流保护。
- **外部调用容错重试** — 对外部服务异常进行可重试/不可重试分类，仅对网络抖动、限流与服务端临时故障执行指数退避重试。
- **Checkpoint 与过期任务回收** — 流水线按阶段持久化 Checkpoint，结合任务租约与过期任务回收机制，服务重启或节点异常后自动从最近成功阶段续跑，减少重复计算。

---

## 业务流程

```mermaid
flowchart LR
    A["上传面试录音<br/>(分片直传 OSS)"] --> B["音频规范化转码<br/>(FFmpeg)"]
    B --> C["多人语音转写<br/>(ASR + 说话人分离)"]
    C --> D["AI 初步校对"]
    D --> E["人工精校与审阅<br/>(音频 ↔ 逐字稿联动)"]
    E --> F1["手动触发问答提取<br/>(微观单题精修)"]
    E --> F2["手动触发智能摘要<br/>(宏观总结与动态章节)"]
    F1 --> G["音文联动复盘<br/>与 Markdown 导出"]
    F2 --> G
```

---

## 系统架构

```mermaid
flowchart TB
    subgraph Client["前端工作台 (Vue 3 + TypeScript)"]
        UI["档案列表 / 复盘详情 / 音文联动"]
        Uploader["分片直传客户端 (Web Worker MD5)"]
    end

    Nginx["Nginx 反向代理 (静态托管 / /api 反代)"]

    subgraph Backend["后端服务 (Java 21 + Spring Boot 3)"]
        API["REST API 与入口限流"]
        Biz["核心业务服务<br/>(档案 / 上传会话 / 逐字稿 / 问答 / 智能摘要 / 导出)"]
        Pipeline["异步分析流水线<br/>(任务状态机 / Checkpoint / 过期任务回收)"]
        Integration["外部服务集成层<br/>(出口限流 + 分类重试)"]
    end

    subgraph Infra["数据与中间件"]
        MySQL["MySQL 8<br/>(业务数据 / 任务状态 / Checkpoint)"]
        Redis["Redis 7 + Redisson<br/>(双层令牌桶 / 内容去重锁)"]
        MQ["RocketMQ 5.3.1<br/>(双 Topic 异步调度 / DLQ)"]
        OSS["阿里云 OSS<br/>(私有 Bucket)"]
    end

    subgraph External["音视频与外部 AI 服务"]
        FFmpeg["FFmpeg 本地转码"]
        ASR["阿里云百炼 Paraformer-v2"]
        LLM["DeepSeek API"]
    end

    UI --> Nginx
    Uploader --> Nginx
    Nginx --> API
    Uploader -. "分片预签名直传" .-> OSS
    API --> Biz
    Biz --> MySQL
    Biz --> MQ
    MQ --> Pipeline
    Pipeline --> MySQL
    Pipeline --> Redis
    Pipeline --> Integration
    API --> Redis
    Integration --> OSS
    Integration --> FFmpeg
    Integration --> ASR
    Integration --> LLM
```

---

## 技术栈

| 层次 | 技术选型 | 说明 |
| :--- | :--- | :--- |
| **前端界面** | Vue 3.5 + Vite 6 + TypeScript + Element Plus + Tailwind CSS + SparkMD5 | 双页面工作台、音文三向联动、Web Worker 分片直传、独立 Demo 模式 |
| **后端核心** | Java 21 + Spring Boot 3.4.13 + MyBatis-Plus 3.5 | REST API、参数校验、任务状态机与模块化单体编排 |
| **数据与存储** | MySQL 8 + Flyway + 阿里云 OSS（私有 Bucket） | 档案/任务/逐字稿/问答/智能摘要/上传会话持久化、版本化表结构迁移、私有存储分片直传与动态签名播放 |
| **异步与调度** | RocketMQ 5.3.1 / Spring 有界线程池 | 双模式异步派发、双 Topic 长短任务隔离、发送补偿、死信队列与断点恢复 |
| **分布式协调与容错** | Redis 7 + Redisson 3.45 | 分布式内容去重锁、Redis + Lua 双层令牌桶限流、外部异常分类与指数退避重试 |
| **音视频与 AI** | FFmpeg + 阿里云百炼 Paraformer-v2 + DeepSeek | 音频 16kHz 单声道转码、多人语音转写与说话人分离、AI 初步校对、结构化问答提取与智能摘要生成 |
| **容器编排** | Docker Compose | 支持 `deploy/` 六容器一键部署，以及本地开发轻量（仅 MySQL）/完整（MySQL + Redis + RocketMQ）模式 |

---

## 快速部署（Docker Compose 一键启动，推荐）

无需安装 JDK、Maven、Node.js 或 FFmpeg，只需安装 **Docker（Compose v2）** 即可一键拉起完整六容器服务（前端 Nginx + 后端 Java 21/FFmpeg + MySQL 8 + Redis 7 + RocketMQ 5.3.1）：

1. 从 GitHub Release 下载独立部署包 `interview-replay-deploy-vX.Y.Z.zip` 并解压（或直接进入本仓库 `deploy/` 目录）；
2. 复制环境变量模板并填入 `MYSQL_PASSWORD`、阿里云 OSS（私有 Bucket）、`DASHSCOPE_API_KEY` 与 `DEEPSEEK_API_KEY`：
   ```bash
   cp .env.example .env          # Windows PowerShell 请使用 Copy-Item .env.example .env
   ```
3. 启动服务并访问统一入口 `http://127.0.0.1:8080`（默认仅绑定本机，不暴露中间件端口）：
   ```bash
   docker compose up -d
   ```

完整的 OSS 跨域（CORS）配置、Windows PowerShell 注意事项、数据备份与恢复、版本升级及常见问题排查，请参阅 **[deploy/DEPLOY.md](deploy/DEPLOY.md)**。

> 如需从本仓库源码本地构建并启动全栈容器：
> ```bash
> cp deploy/.env.example deploy/.env
> docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.build.yml --env-file deploy/.env up -d --build
> ```

---

## 本地源码开发运行

### 环境要求

| 组件 | 要求 | 说明 |
| :--- | :--- | :--- |
| JDK | 21 | 后端编译与运行环境 |
| Maven | 3.8+ | 后端构建与测试 |
| Node.js | 20+ | 前端依赖安装与 Vite 开发服务器 |
| Docker | Compose v2 | 启动本地 MySQL 8（及可选 Redis 7、RocketMQ 5.3.1） |
| FFmpeg | 需包含 `ffmpeg` 与 `ffprobe` | 音频规范化转码与时长探测 |

建议先确认本机基础命令可用：

```bash
java -version
mvn -version
node -version
docker compose version
ffmpeg -version
```

### 1. 配置环境变量

```bash
cp .env.example .env
```

编辑根目录 `.env`，填入本地 `MYSQL_PASSWORD` 以及阿里云 OSS（私有 Bucket）、阿里云百炼（`DASHSCOPE_API_KEY`）与 DeepSeek（`DEEPSEEK_API_KEY`）配置。

> 密钥文件 `.env` 已加入 `.gitignore`，严禁提交到 Git 仓库。后端与本地中间件默认仅绑定 `127.0.0.1`。

### 2. 启动本地基础设施

项目支持**轻量开箱**与**完整中间件**两种运行模式，按需选择其一即可：

- **模式 A：轻量模式（仅 MySQL 8，使用本地有界线程池，适合快速体验）**

  ```bash
  docker compose up -d
  ```

- **模式 B：完整模式（MySQL 8 + Redis 7 + RocketMQ 5.3.1，启用 MQ 调度、去重与限流）**

  ```bash
  docker compose --profile mq up -d
  ```

  在 `.env` 中开启对应开关（或作为启动环境变量传入）：

  ```dotenv
  ANALYSIS_DISPATCHER_MODE=rocketmq
  ROCKETMQ_NAME_SERVER=127.0.0.1:9876
  ROCKETMQ_PRODUCER_GROUP=interview-analysis-producer-group
  ANALYSIS_DEDUP_ENABLED=true
  ANALYSIS_RATE_LIMIT_ENABLED=true
  ```

### 3. 启动后端服务（默认监听 `127.0.0.1:8080`）

```bash
cd backend
mvn test             # 运行单元与核心回归测试（Mock 外部服务，不消耗计费 API）
mvn spring-boot:run
```

启动后会自动通过 Flyway 执行 `db/migration/` 下的版本化迁移脚本（`V1` 基线、`V2` 多场景扩展表与 `V3` 任务投递代次列）初始化与迁移数据表，可另开终端确认接口可用：

```bash
curl http://127.0.0.1:8080/api/v1/interviews
```

### 4. 启动前端界面（默认监听 `127.0.0.1:5173`）

```bash
cd frontend
npm ci
npm run dev
```

打开浏览器访问：
- **正常模式（连接本地后端）**：`http://127.0.0.1:5173/`
- **独立 Demo 模式（无需启动后端与中间件，内置模拟数据与可播放音频）**：`http://127.0.0.1:5173/?demo`

### 常见问题

| 现象 | 处理方式 |
| :--- | :--- |
| MySQL `3306` 端口冲突 | 在 `.env` 中将 `MYSQL_PORT` 改为 `3307` 后重新执行 `docker compose up -d` |
| 启用完整模式后连不上 Redis 或 RocketMQ | 执行 `docker compose --profile mq ps` 确认 `redis`、`rmq-namesrv`、`rmq-broker` 均处于运行状态 |
| 上传音频后转码失败 | 确认 `ffmpeg` 与 `ffprobe` 已加入系统 `PATH` 且在终端可直接执行 |
| 前端直传 OSS 报 CORS 或签名错误 | 检查 OSS 私有 Bucket 是否放行本机前端源（`PUT`、`ETag` 暴露头）以及 `.env` 中 `OSS_ENDPOINT` / AK 配置 |
| ASR 或问答提取报鉴权失败 | 检查 `.env` 中的 `DASHSCOPE_API_KEY`、`DEEPSEEK_API_KEY` 及模型名称，修改后重启后端 |

停止本地容器（保留持久化卷数据）：

```bash
docker compose --profile mq down
```

---

## 目录结构

```text
InterviewReplay/
├── backend/                     # Java 21 + Spring Boot 3 后端服务
│   └── src/main/java/com/interviewreplay/
│       ├── controller/          # REST API 控制器
│       ├── service/             # 档案、分片上传、逐字稿、问答、智能摘要与导出业务
│       ├── pipeline/            # 异步调度、任务状态机、内容去重与断点恢复
│       ├── resilience/          # 双层令牌桶限流与外部调用容错重试
│       ├── integration/         # 外部服务集成层（OSS / FFmpeg / ASR / LLM）
│       ├── entity/ & mapper/    # 数据模型、DTO/VO 与持久化层
│       └── common/ & config/    # 统一响应、错误码、枚举与配置项
├── frontend/                    # Vue 3 + Vite + TypeScript 前端工作台
│   └── src/
│       ├── views/               # 面试档案列表页、面试复盘详情页
│       ├── components/          # 悬浮播放器、逐字稿精校、问答卡片、智能摘要、分片上传与统一确认弹窗
│       ├── api/ & types/        # 接口客户端、独立 Demo 数据层与类型定义
│       └── utils/ & workers/    # 分片直传、断点续传与 Web Worker MD5 计算
├── deploy/                      # 独立一键部署包（六容器 Compose 编排、配置模板与部署指南）
├── docker/                      # 本地开发中间件配置（RocketMQ Broker 配置）
├── docker-compose.yml           # 本地开发中间件编排文件（MySQL / Redis / RocketMQ）
├── .env.example                 # 环境变量模板
├── README.md                    # 中文文档（主文档）
└── README_EN.md                 # English README
```

---

## 隐私与计费提示

- 面试录音属于个人敏感数据，默认所有服务均仅绑定本机 `127.0.0.1` 运行。
- 音频转写与问答提取需调用第三方对象存储、ASR 与大模型 API，将产生相应的外部服务费用；运行 `mvn test` 默认全部 Mock 外部依赖，不消耗任何计费额度。

---

## License

本项目基于 [MIT License](LICENSE) 开源。
