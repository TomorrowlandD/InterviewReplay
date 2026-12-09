# InterviewReplay Docker Compose 一键部署指南

本指南面向希望通过 **Docker Compose** 一键运行完整版 InterviewReplay（前端 Nginx + 后端 Java 21/FFmpeg + MySQL 8 + Redis 7 + RocketMQ 5.3.1）的个人用户。无需安装 JDK、Maven、Node.js 或 FFmpeg，也无需克隆完整源码。

> **安全与隐私提示**：本应用为单用户本机自部署模式，默认仅监听 `127.0.0.1:8080`，MySQL / Redis / RocketMQ 均不向宿主机暴露端口。面试录音与文本会调用您配置的第三方云服务（阿里云 OSS、阿里云百炼 ASR、DeepSeek），请妥善保管 `.env` 文件，切勿泄露。

---

## 一、环境要求

| 平台 | 最低要求 | 说明 |
| :--- | :--- | :--- |
| **Linux** | Docker Engine 24+ 与 Docker Compose v2 (`docker compose`) | 推荐 `x86_64` (`linux/amd64`) |
| **Windows** | Windows 10/11 + Docker Desktop（启用 WSL2 后端）+ PowerShell | 建议为 WSL2 分配至少 **4GB～6GB** 内存 |
| **磁盘空间** | 建议预留 **≥ 5GB** 可用空间 | 用于基础镜像、数据库数据卷及大音频转码临时文件 |

确认 Docker 环境可用：

```bash
docker compose version
```

---

## 二、准备云服务与 OSS 跨域规则（CORS）

启动前，请准备以下 3 项外部服务凭证：

1. **阿里云 OSS（私有 Bucket）**：获取 `OSS_ENDPOINT`、`OSS_REGION`、`OSS_BUCKET_NAME`、`OSS_ACCESS_KEY_ID`、`OSS_ACCESS_KEY_SECRET`。
2. **阿里云百炼 DashScope**：获取 `DASHSCOPE_API_KEY`（用于 `paraformer-v2` 多人语音转写）。
3. **DeepSeek API**：获取 `DEEPSEEK_API_KEY`（用于 AI 逐字稿校对、问答提取与智能摘要）。

### 必配步骤：阿里云 OSS Bucket CORS 规则

大文件录音采用浏览器分片直传 OSS，必须在阿里云 OSS 控制台对应 Bucket 的 **数据安全 → 跨域设置（CORS）** 中添加如下规则：

| 配置项 | 填写值 |
| :--- | :--- |
| **来源（Allowed Origins）** | `http://127.0.0.1:8080` 和 `http://localhost:8080`（若在 `.env` 修改了 `APP_PORT`，请同步替换端口） |
| **允许 Methods** | `GET`、`PUT`、`HEAD` |
| **允许 Headers** | `*` |
| **暴露 Headers** | `ETag` |
| **缓存时间（秒）** | `600` |

---

## 三、快速启动

### 1. 解压独立部署包并进入目录

从 GitHub Release 下载 `interview-replay-deploy-vX.Y.Z.zip` 并解压，进入解压后的目录（内含 `docker-compose.yml`、`.env.example`、`docker/rocketmq/broker-docker.conf`）。

### 2. 创建并编辑 `.env` 配置文件

- **Linux / macOS（Bash）**：
  ```bash
  cp .env.example .env
  ```

- **Windows（PowerShell）**：
  ```powershell
  Copy-Item .env.example .env
  ```
  > **Windows 编码提醒**：请使用 VS Code 或记事本以 **UTF-8（无 BOM）** 编码保存 `.env`，避免使用 Windows PowerShell 5.1 的 `Out-File -Encoding UTF8`（会写入 BOM 头导致首行环境变量解析失败）。

打开 `.env`，填入所有必填项：`MYSQL_PASSWORD`、`OSS_*`、`DASHSCOPE_API_KEY`、`DEEPSEEK_API_KEY`。如需修改本机访问端口，修改 `APP_PORT`（默认 `8080`）。

### 3. 一键启动全部服务

```bash
docker compose up -d
```

首次启动需拉取镜像并等待 MySQL、RocketMQ Broker 与后端完成初始化（约 1～2 分钟）。查看启动状态：

```bash
docker compose ps
```

当 `mysql`、`redis`、`rocketmq-namesrv`、`rocketmq-broker`、`backend`、`frontend` 全部显示 `Up (healthy)` 后，打开浏览器访问：

- **http://127.0.0.1:8080**（或您自定义的 `APP_PORT`）

---

## 四、日常管理（停止、重启与日志查看）

```bash
# 查看实时运行日志（可指定服务名，如 backend / frontend / rocketmq-broker）
docker compose logs -f backend

# 停止并移除容器（安全保留 MySQL 与 RocketMQ 持久化数据卷）
docker compose down

# 重新启动
docker compose up -d
```

> **切勿轻易执行 `docker compose down -v`**：`-v` 参数会删除 `mysql_data` 等持久化数据卷，导致所有历史面试档案永久丢失！

---

## 五、数据备份与恢复

本编排文件顶层固定了项目名 `name: interview-replay`，数据持久化在以下两个 Docker 命名卷中：
- `interview-replay_mysql_data`：所有面试档案、逐字稿、问答复盘、智能摘要与上传会话数据
- `interview-replay_rocketmq_broker_store`：RocketMQ 队列消息存储

### 1. 备份 MySQL 数据库（建议每次升级前必做）

- **Linux（Bash）**：
  ```bash
  docker compose exec -T mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers "$MYSQL_DATABASE"' > backup-$(date +%Y%m%d-%H%M%S).sql
  ```

- **Windows（PowerShell 7+ / PowerShell 5.1 通用安全写法）**：
  ```powershell
  $ts = Get-Date -Format "yyyyMMdd-HHmmss"
  docker compose exec -T mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers "$MYSQL_DATABASE"' | Set-Content -Path "backup-$ts.sql" -Encoding utf8NoBOM
  ```
  > 若使用旧版 Windows PowerShell 5.1（不支持 `utf8NoBOM`），可使用 `cmd /c "docker compose exec -T mysql sh -c \"mysqldump -uroot -p\$MYSQL_ROOT_PASSWORD --single-transaction --routines --triggers \$MYSQL_DATABASE\" > backup.sql"`。

### 2. 从备份文件恢复 MySQL

- **Linux（Bash）**：
  ```bash
  docker compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE"' < backup.sql
  ```

- **Windows（PowerShell）**：
  ```powershell
  Get-Content -Raw backup.sql | docker compose exec -T mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" "$MYSQL_DATABASE"'
  ```

---

## 六、版本升级

由于 `docker-compose.yml` 固定了 `name: interview-replay`，无论您在原目录更新 `APP_VERSION`，还是下载解压新版独立部署包目录并复制旧 `.env`，都会自动挂载原有的 `interview-replay_mysql_data` 数据卷，后端启动时会通过 **Flyway** 自动完成增量表结构迁移。

标准升级步骤：

```bash
# 1. 升级前先备份数据库（参见第五节）
# 2. 更新 .env 中的 APP_VERSION（例如改为 1.1.0，或使用 latest）
# 3. 拉取新版本镜像并平滑重建应用容器
docker compose pull
docker compose up -d
```

若升级后遇到异常，可将 `.env` 中的 `APP_VERSION` 改回旧版本号并重新 `docker compose up -d`，必要时按第五节导入升级前备份的 `.sql` 文件回滚数据。

---

## 七、常见问题排查（FAQ）

| 现象 | 可能原因 | 解决方法 |
| :--- | :--- | :--- |
| `docker compose up -d` 报错提示缺少变量 | `.env` 未创建或必填项为空 | 确认当前目录存在 `.env` 且已填写 `MYSQL_PASSWORD`、`OSS_*`、`DASHSCOPE_API_KEY`、`DEEPSEEK_API_KEY`。 |
| `127.0.0.1:8080` 端口被占用 | 本机已有服务监听 8080 | 在 `.env` 中将 `APP_PORT` 改为 `18080`（并同步更新 OSS CORS 来源），再执行 `docker compose up -d`。 |
| 上传音频时前端报网络错误或 CORS / 403 | OSS Bucket 未配置对应端口的 CORS，或未暴露 `ETag` 头 | 按第二节检查 OSS CORS 规则中的来源、Methods（`GET, PUT, HEAD`）与 Expose Headers（`ETag`）。 |
| Windows 下容器频繁 OOMKilled 或启动极慢 | WSL2 分配内存不足 | 在 `C:\Users\<用户名>\.wslconfig` 中设置 `[wsl2]` 下 `memory=6GB`，执行 `wsl --shutdown` 后重启 Docker Desktop。 |
| Windows 下读取 `.env` 首个变量失败 | 文件带 UTF-8 BOM 头 | 用 VS Code 右下角将编码切换为 `UTF-8`（无 BOM）并保存。 |
| `backend` 长时间 `starting` 或重启 | 等待 MySQL / RocketMQ 就绪，或密码与已有数据卷不一致 | 执行 `docker compose logs -f backend` 查看详细报错；注意已有 `mysql_data` 卷初始化后修改 `.env` 中的 `MYSQL_PASSWORD` 不会更改库内密码。 |
| 国内网络拉取 GHCR / Docker Hub 镜像缓慢 | 跨境网络波动 | 在 Docker Desktop / Docker Daemon 配置镜像加速，或克隆源码仓库后执行 `docker compose -f deploy/docker-compose.yml -f deploy/docker-compose.build.yml --env-file deploy/.env up -d --build` 本地构建。 |
