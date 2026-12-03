<div align="center">

# InterviewReplay

**面向技术岗求职者的面试录音结构化复盘与个人知识沉淀工具**

将几十分钟的面试录音转化为**可精准回听、可人工校对、可结构化复盘、可一键导出 Markdown** 的个人面试档案。

<p>
  <img src="https://img.shields.io/badge/Java-21-ED8B00?style=flat" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring%20Boot-3.4.13-6DB33F?style=flat" alt="Spring Boot 3.4.13" />
  <img src="https://img.shields.io/badge/MyBatis--Plus-3.5-2F80ED?style=flat" alt="MyBatis-Plus 3.5" />
  <img src="https://img.shields.io/badge/Vue-3-4FC08D?style=flat" alt="Vue 3" />
  <img src="https://img.shields.io/badge/MySQL-8.0-4479A1?style=flat" alt="MySQL 8" />
  <img src="https://img.shields.io/badge/FFmpeg-Audio-007808?style=flat" alt="FFmpeg" />
  <img src="https://img.shields.io/badge/Aliyun-OSS%20%2B%20Paraformer-FF6A00?style=flat" alt="Aliyun OSS + Paraformer" />
  <img src="https://img.shields.io/badge/DeepSeek-LLM-1F2937?style=flat" alt="DeepSeek LLM" />
  <img src="https://img.shields.io/badge/License-MIT-007EC6?style=flat" alt="License MIT" />
</p>

</div>

---

## 项目预览

> 🚧 界面截图与演示动图占位，待验收完成后补充。

<!--
![面试档案列表页](docs/assets/preview-list.png)
![面试复盘详情页（音文三向联动）](docs/assets/preview-detail.png)
-->

---

## 技术栈

| 层次 | 技术选型 | 说明 |
| --- | --- | --- |
| **后端核心** | Java 21 + Spring Boot 3.4.13 + Maven | REST API、参数校验、全局异常处理、模块化单体编排 |
| **数据持久层** | MyBatis-Plus 3.5 + MySQL 8 | 面试档案、异步任务状态、逐字稿（原稿与修订）、结构化问答 |
| **异步与可靠性** | Spring 有界线程池 + DB 状态机 + 启动自愈 | 事务提交后派发、重提原子替换、服务重启自动恢复或转为可重试失败 |
| **存储与音视频** | 阿里云 OSS（私有 Bucket）+ FFmpeg | 私有对象存储与临时签名 URL 播放、音频单声道 16kHz 规范化转码 |
| **外部 AI 服务** | 阿里云百炼 Paraformer-v2 + DeepSeek | 异步长音频转写与说话人分离、增量 Patch 逐字稿纠错、扁平问答提取 |
| **前端界面** | Vue 3 + Vite + TypeScript + Element Plus + Tailwind CSS | 面试档案列表页、面试复盘详情页（音文三向联动 + 独立 Demo 模式） |

---

## 本地运行

### 1. 环境要求
- JDK 21、Maven 3.8+
- Node.js 20+（npm）
- Docker & Docker Compose（用于运行本地 MySQL 8）
- FFmpeg（包含 `ffmpeg` 与 `ffprobe`）

### 2. 配置环境变量
复制 `.env.example` 为根目录 `.env` 并填入本地 MySQL、阿里云 OSS 私有 Bucket、百炼与 DeepSeek 配置：

```bash
cp .env.example .env
```

> 密钥文件 `.env` 已加入 `.gitignore`，严禁提交至 Git 仓库。若本机 `3306` 端口被占用，可将 `.env` 中的 `MYSQL_PORT` 调整为 `3307`。

### 3. 启动 MySQL 8
```bash
docker compose up -d
```

### 4. 启动后端服务（默认监听 `127.0.0.1:8080`）
```bash
cd backend
mvn test          # 运行全部单元与回归测试（Mock 外部服务，不消耗计费 API）
mvn spring-boot:run
```

### 5. 启动前端界面（默认监听 `127.0.0.1:5173`）
```bash
cd frontend
npm ci
npm run dev
```

打开浏览器访问：
- **完整模式（连接本地后端）**：`http://127.0.0.1:5173/`
- **独立 Demo 模式（无需启动后端与 MySQL，内置模拟数据与可播放音频）**：`http://127.0.0.1:5173/?demo`

---

## 目录结构

```text
InterviewReplay/
├── backend/                          # Java 21 + Spring Boot 3 后端工程
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/com/interviewreplay/
│       │   │   ├── common/           # 统一响应、业务错误码、状态与领域枚举、全局异常
│       │   │   ├── config/           # MyBatis-Plus、CORS、外部服务属性配置
│       │   │   ├── controller/       # REST API 控制器
│       │   │   ├── entity/           # 数据库实体与 DTO / VO
│       │   │   ├── integration/      # 外部慢 IO 隔离层（OSS / FFmpeg / ASR / LLM）
│       │   │   ├── mapper/           # MyBatis-Plus Mapper
│       │   │   ├── pipeline/         # 异步流水线、有界线程池、阶段执行器与启动自愈
│       │   │   └── service/          # 档案、音频、逐字稿、问答、彻底删除与导出业务
│       │   └── resources/
│       │       ├── application.yml
│       │       └── db/schema.sql     # MySQL 8 四张核心表 DDL
│       └── test/                     # 单元、切片与核心回归测试（及手动 OSS 连通性自检）
├── frontend/                         # Vue 3 + Vite + TypeScript 前端工程
│   └── src/
│       ├── api/                      # REST API 客户端与独立 Demo/Mock 数据层
│       ├── components/               # 播放器、逐字稿双模式编辑、问答卡片、新建弹窗
│       ├── router/                   # 双页面路由
│       ├── types/                    # 与后端契约对齐的 TypeScript 类型定义
│       ├── utils/                    # 时间格式化、文件校验与状态元数据
│       └── views/                    # 面试档案列表页、面试复盘详情页
├── spike/                            # 前期技术可行性验证脚本（本地音频与输出已忽略）
├── docker-compose.yml                # 本地 MySQL 8 容器编排
├── .env.example                      # 环境变量模板
└── README.md
```
