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
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

**An AI-Powered Structured Interview Review & Personal Knowledge Platform for Tech Job & Graduate Admissions Interviews**

Turn hour-long interview recordings into personal archives that are **accurately replayable, manually editable, structurally organized, and exportable to Markdown in one click**.

✨ **[Live Demo](https://tomorrowlandd.github.io/demos/interview-replay/#/)** · Built-in mock data (UI in Chinese), no sign-up or API keys required

</div>

---

Designed for technical job interviews and graduate admissions interviews, InterviewReplay automatically runs audio transcoding, multi-speaker ASR with speaker diarization, and initial AI proofreading after upload, then pauses for human review. On the detail page, you can play back and refine the transcript with **bidirectional audio–transcript sync**, and trigger **Structured Q&A Extraction** and **Smart Summary Generation** independently or in parallel—combining micro-level Q&A refinement with macro-level navigation, both backed by **timestamp-anchored playback**, manual edit protection, and one-click Markdown export.

## Preview

> Screenshots below show the Simplified Chinese UI.

**1. Interview Review Detail · Q&A Review (Dual-Pane Audio–Transcript Sync & Floating Audio Deck)**

![Interview Review Detail (Q&A)](assets/preview-detail.webp)

**2. Interview Review Detail · Smart Summary (Overview, Core Topics & Timeline)**

![Interview Review Detail (Smart Summary)](assets/preview-summary.webp)

**3. Interview Archive List (3-Scene Badges, 2-Level Filters & Pagination)**

![Interview Archive List](assets/preview-list.webp)

**4. 3-Scene Quick Create Modal & Multipart Direct Upload**

![3-Scene Quick Create Modal](assets/preview-create.webp)

> You can also preview the frontend locally at `http://127.0.0.1:5173/?demo` without starting the backend or middleware.

---

## Core Features & Engineering Design

Long interview audio processing combines four classic engineering challenges: **large file uploads, long-running asynchronous workloads, cost-sensitive external AI APIs, and irreplaceable human-curated notes**. InterviewReplay addresses them across four layers:

### 📝 Semi-Automated Structured Review Workflow

> **Structured Organization Over Subjective AI Scoring** — AI produces high-leverage drafts while keeping final editorial control and review assets in the user's hands.

- **Multi-Scene Adaptation** — Supports structured modeling for Technical Job (`TECH_JOB`), Graduate College (`COLLEGE_UNIFIED`), and Graduate Mentor (`MENTOR_PRIVATE`) interviews, with two-level filtering, pagination, in-place batch management, multi-speaker ASR, custom role mapping, and scene-aware Q&A extraction & smart summaries.
- **Two-Stage Semi-Automated Pipeline** — Uploading audio automatically triggers `Transcoding → ASR → AI Proofreading` and pauses at `READY_FOR_EXTRACT`. You refine the transcript first, then trigger Q&A extraction or smart summary generation independently so upstream ASR errors do not cascade into downstream outputs.
- **Complementary Smart Summary & Structured Q&A** — Smart Summary delivers a macro view (overall summary, dynamically segmented timeline chapters, cross-interview core topics, and follow-up items with transcript-anchored review cues), complementing per-question Q&A cards while staying decoupled from personal handwritten notes.
- **Human Asset Protection & Atomic Replacement** — AI proofreading never overwrites manually edited transcript segments (`MANUAL`). Re-running Q&A extraction or summary generation keeps existing results and notes readable, validates the new output, and swaps atomically—preserving existing work on failure and guarding manual edits with confirmation prompts and optimistic locking.
- **Audio–Transcript Sync & One-Click Export** — Q&A items, summary chapters, and review cues anchor to transcript segment IDs (`seq_id`) and resolve precise millisecond timestamps for instant playback jump and transcript highlighting. Export summaries, personal notes, and Q&A items to Markdown in one click, or permanently delete an archive along with all associated private OSS objects.

### ☁️ Reliable Large-File Direct Upload

> Bypass the application server by uploading large recordings directly to object storage with resumable sessions and per-part retries.

- **Multipart Direct Upload to Private OSS** — The backend issues short-lived presigned URLs per part (5 MB default part size, up to 2 GB per file). The frontend computes the file MD5 in a Web Worker and uploads parts directly to Aliyun OSS, minimizing backend bandwidth and memory overhead.
- **Resumable Uploads & Per-Part Retry** — Upload session state is persisted in MySQL. After a page refresh or network drop, only unfinished parts are uploaded, and failed parts retry independently.
- **Merge-Stage Crash Recovery** — If the server crashes during multipart completion (`COMPLETING`), recovery logic reconciles actual OSS state to either finish cleanly or roll back safely.

### ⚡ Asynchronous Peak Shaving & Content-Level Deduplication

> Return immediately on submission, isolate long and short workloads asynchronously, and reuse prior results for identical recordings.

- **Dual-Mode Async Dispatch & Fault Isolation** — Runs out of the box on a bounded local thread pool (MySQL only). Enabling RocketMQ mode isolates Stage 1 (long audio jobs) and Stage 2 (short LLM jobs) via dedicated topics and consumer groups, backed by an MQ send compensator and a Dead-Letter Queue (DLQ). Smart Summary shares the same async scheduling, resilience, and recovery infrastructure while maintaining an independent state machine from Q&A extraction.
- **CAS-Driven Job State Machine** — Database Compare-And-Swap (CAS) transitions guarantee state consistency under concurrent submissions and retries.
- **Content-Level Deduplication & 3-Tier Artifact Reuse** — Uses full-file MD5 fingerprints and Redisson distributed locks to reuse existing artifacts based on processing configuration, avoiding redundant transcoding, ASR, and LLM API costs.

### 🛡️ Rate Limiting, Fault Tolerance & Stage-Level Checkpoint Recovery

> Protect system ingress and external API quotas, and automatically resume from the last succeeded stage after crashes or restarts.

- **Two-Layer Token Bucket Rate Limiting** — Atomic Redis + Lua token buckets guard both high-frequency write endpoints (ingress) and external ASR/LLM calls (egress), with Fail-Open fallback if Redis is unavailable.
- **Classified Retry with Exponential Backoff** — Classifies external API failures into retryable vs. non-retryable, applying exponential backoff only to transient network blips, rate limits, and temporary upstream errors.
- **Checkpoints & Expired Lease Recovery** — Persists stage-level checkpoints alongside lease heartbeats and an expired-lease reaper (`execution_version` fencing prevents split-brain writes), resuming interrupted jobs from their last completed stage.

---

## Workflow

```mermaid
flowchart LR
    A["Upload Interview Audio<br/>(Multipart Direct to OSS)"] --> B["Audio Normalization<br/>(FFmpeg)"]
    B --> C["Multi-Speaker ASR<br/>(Diarization)"]
    C --> D["AI Proofreading"]
    D --> E["Manual Review & Refinement<br/>(Audio ↔ Transcript Sync)"]
    E --> F1["Trigger Q&A Extraction<br/>(Micro Per-Question Review)"]
    E --> F2["Trigger Smart Summary<br/>(Macro Overview & Chapters)"]
    F1 --> G["Synced Playback Review<br/>& Markdown Export"]
    F2 --> G
```

---

## System Architecture

```mermaid
flowchart TB
    subgraph Client["Frontend Workbench (Vue 3 + TypeScript)"]
        UI["Archive List / Review Detail / Audio–Text Sync"]
        Uploader["Multipart Direct Uploader (Web Worker MD5)"]
    end

    Nginx["Nginx Reverse Proxy (Static Assets & /api)"]

    subgraph Backend["Backend Service (Java 21 + Spring Boot 3)"]
        API["REST API & Ingress Rate Limiting"]
        Biz["Core Business Services<br/>(Archive / Upload Session / Transcript / Q&A / Summary / Export)"]
        Pipeline["Async Analysis Pipeline<br/>(State Machine / Checkpoints / Lease Reaper)"]
        Integration["External Integration Layer<br/>(Egress Rate Limiting + Classified Retry)"]
    end

    subgraph Infra["Data & Middleware"]
        MySQL["MySQL 8<br/>(Domain Data / Job State / Checkpoints)"]
        Redis["Redis 7 + Redisson<br/>(Two-Layer Token Bucket / Dedup Lock)"]
        MQ["RocketMQ 5.3.1<br/>(Dual-Topic Async Dispatch / DLQ)"]
        OSS["Aliyun OSS<br/>(Private Bucket)"]
    end

    subgraph External["Media & External AI Services"]
        FFmpeg["Local FFmpeg Transcoding"]
        ASR["Aliyun DashScope Paraformer-v2"]
        LLM["DeepSeek API"]
    end

    UI --> Nginx
    Uploader --> Nginx
    Nginx --> API
    Uploader -. "Presigned Multipart Direct Upload" .-> OSS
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

## Tech Stack

| Layer | Technologies | Notes |
| :--- | :--- | :--- |
| **Frontend** | Vue 3.5 + Vite 6 + TypeScript + Element Plus + Tailwind CSS + SparkMD5 | 2-page workbench, 3-way audio–text sync, Web Worker multipart direct upload, standalone `?demo` mode |
| **Backend Core** | Java 21 + Spring Boot 3.4.13 + MyBatis-Plus 3.5 | REST API, validation, CAS job state machine, modular monolith orchestration |
| **Data & Storage** | MySQL 8 + Flyway + Aliyun OSS (Private Bucket) | Persistence for archives/jobs/transcripts/Q&A/summaries/upload sessions, versioned migrations, private direct upload & signed playback URLs |
| **Async & Scheduling** | RocketMQ 5.3.1 / Spring Bounded Thread Pool | Dual-mode dispatch, dual-topic workload isolation, send compensation, DLQ, and checkpoint recovery |
| **Coordination & Resilience** | Redis 7 + Redisson 3.45 | Distributed content-dedup lock, Redis + Lua two-layer token bucket rate limiter, classified exponential backoff |
| **Media & AI** | FFmpeg + Aliyun DashScope Paraformer-v2 + DeepSeek | 16kHz mono audio normalization, multi-speaker ASR & diarization, AI proofreading, Q&A extraction, and smart summary |
| **Container Orchestration** | Docker Compose | Supports 6-container one-click deployment (`deploy/`) as well as lightweight (MySQL only) or full (MySQL + Redis + RocketMQ) local dev |

---

## Quick Deployment (Docker Compose, Recommended)

No JDK, Maven, Node.js, or FFmpeg installation required—only **Docker (Compose v2)** is needed to launch the full 6-container stack (Frontend Nginx + Backend Java 21/FFmpeg + MySQL 8 + Redis 7 + RocketMQ 5.3.1):

1. Download and extract `interview-replay-deploy-vX.Y.Z.zip` from GitHub Releases (or enter the `deploy/` directory in this repository).
2. Copy the environment template and fill in `MYSQL_PASSWORD`, Aliyun OSS (Private Bucket), `DASHSCOPE_API_KEY`, and `DEEPSEEK_API_KEY`:
   ```bash
   cp .env.example .env          # On Windows PowerShell: Copy-Item .env.example .env
   ```
3. Start all services and open `http://127.0.0.1:8080` (bound to localhost only; middleware ports are not exposed):
   ```bash
   docker compose up -d
   ```

For full OSS CORS rules, Windows PowerShell tips, database backup/restore, upgrades, and troubleshooting, see **[deploy/DEPLOY.md](deploy/DEPLOY.md) (Chinese)**.

> To build and launch the full container stack locally from source:
> ```bash
> cp deploy/.env.example deploy/.env
> docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.build.yml --env-file deploy/.env up -d --build
> ```

---

## Local Development Setup

### Prerequisites

| Component | Requirement | Purpose |
| :--- | :--- | :--- |
| JDK | 21 | Backend compilation and runtime |
| Maven | 3.8+ | Backend build and tests |
| Node.js | 20+ | Frontend dependencies and Vite dev server |
| Docker | Compose v2 | Local MySQL 8 (and optional Redis 7, RocketMQ 5.3.1) |
| FFmpeg | Includes `ffmpeg` & `ffprobe` | Audio normalization and duration probing |

Verify local tools:

```bash
java -version
mvn -version
node -version
docker compose version
ffmpeg -version
```

### 1. Configure Environment Variables

```bash
cp .env.example .env
```

Edit `.env` in the repository root and fill in `MYSQL_PASSWORD`, Aliyun OSS (Private Bucket), Aliyun DashScope (`DASHSCOPE_API_KEY`), and DeepSeek (`DEEPSEEK_API_KEY`).

> `.env` is listed in `.gitignore` and must never be committed. Backend and local middleware bind to `127.0.0.1` by default.

### 2. Start Local Infrastructure

Choose either **Lightweight** or **Full Middleware** mode:

- **Mode A: Lightweight (MySQL 8 only, local bounded thread pool)**

  ```bash
  docker compose up -d
  ```

- **Mode B: Full (MySQL 8 + Redis 7 + RocketMQ 5.3.1, enables MQ dispatch, dedup, and rate limiting)**

  ```bash
  docker compose --profile mq up -d
  ```

  Enable the corresponding switches in `.env` (or pass as environment variables):

  ```dotenv
  ANALYSIS_DISPATCHER_MODE=rocketmq
  ROCKETMQ_NAME_SERVER=127.0.0.1:9876
  ROCKETMQ_PRODUCER_GROUP=interview-analysis-producer-group
  ANALYSIS_DEDUP_ENABLED=true
  ANALYSIS_RATE_LIMIT_ENABLED=true
  ```

### 3. Start Backend (`127.0.0.1:8080`)

```bash
cd backend
mvn test             # Run unit & core regression tests (all external services mocked; zero API cost)
mvn spring-boot:run
```

On startup, Flyway automatically runs versioned migrations under `db/migration/` (`V1` baseline, `V2` multi-scene extension tables, and `V3` job dispatch generation) to initialize and migrate the database. Verify the API in another terminal:

```bash
curl http://127.0.0.1:8080/api/v1/interviews
```

### 4. Start Frontend (`127.0.0.1:5173`)

```bash
cd frontend
npm ci
npm run dev
```

Open in your browser:
- **Standard mode (connected to local backend)**: `http://127.0.0.1:5173/`
- **Standalone Demo mode (no backend/middleware required, built-in mock data & playable audio)**: `http://127.0.0.1:5173/?demo`

### Troubleshooting

| Issue | Resolution |
| :--- | :--- |
| MySQL `3306` port conflict | Change `MYSQL_PORT` to `3307` in `.env` and re-run `docker compose up -d` |
| Cannot connect to Redis or RocketMQ in Full mode | Run `docker compose --profile mq ps` and verify `redis`, `rmq-namesrv`, and `rmq-broker` are running |
| Audio transcoding fails after upload | Ensure both `ffmpeg` and `ffprobe` are on your system `PATH` |
| Direct OSS upload fails with CORS or signature errors | Check private OSS Bucket CORS rules (`PUT`, exposed header `ETag`, local origin) and `OSS_ENDPOINT` / credentials in `.env` |
| ASR or Q&A extraction returns auth errors | Verify `DASHSCOPE_API_KEY`, `DEEPSEEK_API_KEY`, and model names in `.env`, then restart the backend |

Stop local containers (preserving persistent data volumes):

```bash
docker compose --profile mq down
```

---

## Project Structure

```text
InterviewReplay/
├── backend/                     # Java 21 + Spring Boot 3 backend service
│   └── src/main/java/com/interviewreplay/
│       ├── controller/          # REST API controllers
│       ├── service/             # Archive, multipart upload, transcript, Q&A, summary & export services
│       ├── pipeline/            # Async dispatch, job state machine, dedup & checkpoint recovery
│       ├── resilience/          # Two-layer token bucket rate limiting & retry backoff
│       ├── integration/         # External integrations (OSS / FFmpeg / ASR / LLM)
│       ├── entity/ & mapper/    # Domain entities, DTOs/VOs & MyBatis-Plus mappers
│       └── common/ & config/    # Unified responses, error codes, enums & configuration properties
├── frontend/                    # Vue 3 + Vite + TypeScript frontend workbench
│   └── src/
│       ├── views/               # Archive list view & interview review detail view
│       ├── components/          # Floating audio deck, transcript editor, Q&A cards, smart summary, upload & confirm modals
│       ├── api/ & types/        # API client, standalone Demo data layer & TypeScript types
│       └── utils/ & workers/    # Multipart direct uploader, resume logic & Web Worker MD5
├── deploy/                      # Standalone one-click deployment bundle (6-container Compose, templates & guide)
├── docker/                      # Local dev middleware config (RocketMQ Broker config)
├── docker-compose.yml           # Local dev middleware Compose (MySQL / Redis / RocketMQ)
├── .env.example                 # Environment variable template
├── README.md                    # Chinese README (Primary)
└── README_EN.md                 # English README
```

---

## Privacy & API Cost Notice

- Interview recordings contain sensitive personal data; all services bind exclusively to `127.0.0.1` by default.
- Transcription, proofreading, Q&A extraction, and smart summaries invoke third-party cloud storage, ASR, and LLM APIs and incur usage fees. Running `mvn test` mocks all external dependencies and consumes zero paid API quota.

---

## License

This project is open-sourced under the [MIT License](LICENSE).
