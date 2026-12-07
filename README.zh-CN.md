# JVuln Platform

JVuln Platform 是一个 Java CVE 漏洞分析与安全教育平台。输入 CVE 编号后，平台会自动采集漏洞情报、定位修复补丁、分析 Java 代码变更、调用 LLM 推理漏洞根因和触发链，并生成本地教学用产物。

English documentation: [`README.md`](README.md)

## 架构概览

```
jvuln-platform/
├── backend/          # Spring Boot 2.7 (Java 8), 多模块 Maven
│   ├── jvuln-app         # 启动模块 + REST API
│   ├── jvuln-pipeline    # 5 阶段 Pipeline 引擎 + SSE 进度推送
│   ├── jvuln-collector   # Stage 1: 情报采集 (NVD/GHSA/OSV/Gitee)
│   ├── jvuln-patcher     # Stage 2: 补丁定位 + Maven diff 兜底
│   ├── jvuln-analyzer    # Stage 2: JavaParser 静态分析 + Diff 过滤
│   ├── jvuln-llm         # AI 抽象层 (Anthropic + OpenAI-compatible)
│   ├── jvuln-generator   # 阶段 4–5：产物和报告生成
│   └── jvuln-store       # 存储层 (H2 + 文件系统 workspace)
├── frontend/         # Vue 3 + TypeScript + Vite + Element Plus
└── docs/             # 设计文档
```

**存储策略**：H2 存储任务、配置和状态索引；分析数据以 JSON 和文件形式存储在 `backend/workspace/CVE-xxx/`。

**长上下文**：独立的 [`jvuln-optchat`](backend/jvuln-optchat/README.md) 模块按 CVE 保存完整 LLM 请求/响应，并在请求前自动注入有长度预算的历史视图。后台摘要树支持重启恢复、工具和图片归档、原文搜索和展开。默认关闭，可用 `OPTCHAT_ENABLED=true` 启用。

## 环境要求

| 组件 | 版本 |
|------|------|
| Java | 8+ |
| Maven | 3.8+ |
| Node.js | 18+ |
| LLM | Anthropic API 或任意 OpenAI 兼容端点 |

## 快速启动

### 1. 构建后端

```bash
cd backend
mvn install -DskipTests -q
```

### 2. 启动后端

```bash
# 必须从 backend/ 目录启动，因为 H2 数据库路径依赖当前工作目录。
cd backend
java -jar jvuln-app/target/jvuln-app-1.0.0-SNAPSHOT.jar
```

后端默认监听 `http://localhost:8080`。

### 3. 启动前端

```bash
cd frontend
npm install
npm run dev
```

前端默认监听 `http://localhost:5173`。

### 4. 配置 LLM

打开 `http://localhost:5173/settings`。设置页支持保存多个 LLM 配置，同一时间只有一个配置处于激活状态。

| 字段 | 说明 |
|------|------|
| Name | 可选显示名称，例如 `Claude Sonnet via proxy` |
| Provider | `anthropic`、`openai-compat`、`openai`、`deepseek` 或 `ollama` |
| Base URL | API Base URL，例如 `https://api.anthropic.com` 或本地代理地址 |
| API Key | 对应 Provider 的 API Key |
| Model | 模型名称，例如 `claude-sonnet-4-6` |

- **Activate / 激活**：将该配置设为 Pipeline 当前使用的 LLM。
- **Test / 测试**：发送轻量请求验证连通性和凭证有效性。

### Stage 1 PoC/EXP 情报

Stage 1 可使用 Tavily 搜索 CVE 对应的公开 PoC/EXP。GitHub 项目会下载默认分支的完整文件快照到 `references/poc-repositories/`；其他公开 URL 会提交给 MinerU 提取，并将 Markdown 保存到 `references/poc-exp/`。Stage 4 会优先参考这些材料。

识别为安全公告的链接只记录搜索结果，不会下载到这两个 Tavily 资料目录。公告情报仍单独收集。

MinerU 拒绝提取、处理失败或未配置时，程序会自动直接下载网页全文，保存完整 HTML/文本原文及保留代码换行的正文到 `references/poc-exp/`，界面显示「网页全文已保存」。单页下载上限为 8 MiB，超过上限会报错，不会保存截断内容。Stage 1 只嵌入正文预览；Stage 4 可通过 `contentPath` 读取完整正文，文件头同时提供原文路径。若直接下载也失败，会记录 MinerU 和下载的失败原因。

Tavily 搜索遇到超时、网络异常或 HTTP 408/429/5xx 时，按「HTTP 连接」中的重试次数自动重试，采用指数退避；凭据错误等其他 HTTP 4xx 不重试。界面会显示最终失败原因和实际请求次数，并区分「搜索成功但无结果」与「未配置凭据」。搜索失败不影响 Stage 1 收集其他情报，之后可从 Stage 1 重新运行。

在设置页的「PoC/EXP 服务凭据」中保存 Tavily API Key 和 MinerU API Token，即可启用搜索和网页提取，保存后用于后续请求，无需重启。页面配置优先于环境变量 `TAVILY_API_KEY` 和 `MINERU_API_TOKEN`；输入留空会保留当前凭据，勾选清除后移除页面配置并回退到环境变量（如有）。接口只返回配置状态和来源，不返回凭据原文。

GitHub 公开项目无需令牌即可下载；可设置 `GITHUB_TOKEN` 提高 API 限额。使用根目录的 `./start.sh` 启动时，脚本优先读取同目录 `.gittoken` 中的纯文本令牌（公开仓库只读令牌即可），并通过 `GITHUB_TOKEN` 环境变量传给后端；文件不存在时沿用已有的 `GITHUB_TOKEN`，文件为空或读取失败时终止启动。`.gittoken` 已加入 Git 忽略列表，脚本不会输出令牌内容。单个项目归档默认上限为 128 MiB，可通过 `POC_EXP_GITHUB_MAX_ARCHIVE_BYTES` 调整。未配置 Tavily 时会跳过搜索；未配置 MinerU 时仍会直接下载非 GitHub 网页的全文。

### HTTP 超时和重试

在设置页的「代理」面板填写代理类型、主机和端口。「HTTP 连接」和「大模型连接」分别配置是否使用该代理、连接超时、读取超时和重试次数。保存后用于新请求，无需重启。默认重试 3 次（最多 4 次请求），可设为 0 关闭。网络错误、超时及 HTTP 408、429、5xx 会触发退避重试。创建任务等可能产生重复副作用的请求只发送一次；LLM 流已经开始输出后中断时不会重放。

浏览器的只读 API 和进度连接沿用「HTTP 连接」的重试次数。浏览器 API 超时由后端的 `BROWSER_HTTP_TIMEOUT_MS` 配置（默认 300000 ms）；进度流只在建立连接时使用该超时。

## 前端界面与本地化

前端使用 IBM Carbon 风格的深色主题：方正组件、高对比暗色表面、蓝色主操作、语义化状态颜色。

UI 支持中英文切换：

- 中文资源：`frontend/src/locales/zh-CN.ts`
- 英文资源：`frontend/src/locales/en-US.ts`
- i18n 辅助模块：`frontend/src/i18n/index.ts`

语言切换器位于页面 Header。选择结果会持久化到 `localStorage` 的 `jvuln-locale`。默认语言为中文。

## 使用流程

1. 访问 `http://localhost:5173`，点击 **新建分析**。
2. 输入 CVE 编号，例如 `CVE-2025-24813`。
3. 通过 SSE 实时查看 5 阶段分析 Pipeline 进度。
4. 分析完成后查看：
   - **概览 / 情报**：CVSS、CWE、受影响组件、源码仓库和参考信息
   - **补丁 Diff**：Carbon 风格的 `diff2html` 补丁视图，支持左右对比和统一视图
   - **代码分析**：JavaParser 方法分析和 CWE 模式匹配
   - **AI 推理**：触发链、根因、可利用性、修复评估和检测要点
   - **阶段日志**：每个阶段的状态和错误信息
5. 可选：运行 **产品漏洞检测**，检查你的 Java 项目是否受分析的漏洞影响。

## 5 阶段分析 Pipeline

| 阶段 | 名称 | 说明 |
|------|------|------|
| 1 | Intelligence Collection / 情报采集 | 从 NVD、GHSA、OSV、Gitee、Maven 和参考链接采集 CVE 数据，并补全源码仓库、组件和受影响版本线索 |
| 2 | Patch Analysis / 补丁分析 | 定位修复补丁，分析相关 Java 改动，并将补丁证据与公告核对为 `vulnerabilityFacts` |
| 3 | AI Reasoning / AI 推理 | 根据第 2 阶段的事实分析漏洞根因、影响、修复和检测要点 |
| 4 | Artifact Generation / 产物生成 | 生成教学演示，分别验证编译、启动和 PoC |
| 5 | Report Generation / 报告生成 | 汇总前面阶段的结果，生成分析报告 |

分析 Pipeline 支持断点续跑和指定阶段重跑。已完成阶段可从 workspace 文件缓存读取，`fromStage` 可强制从指定阶段重新执行。

Stage 1 现在还会搜索 Gitee issue，并能从 NVD CPE、参考链接 URL 和公告描述中补全 `sourceRepo`、`artifactId`、`affectedTo`。Stage 2 支持从不完整的 Maven 坐标继续推进，在仅有 `artifactId` 时通过 Maven Search 反查 `groupId`，并在 AI 返回补充线索后重试确定性策略。Stage 2 还会写出 `patchEvidence`；Stage 3 会把这些证据升级为 `vulnerabilityFacts`，用于修正 CVE 标题、描述或 CWE 不准确的问题。

Stage 2 的所有补丁定位分支都必须取得修复前、修复后的完整 Java 源码。有 commit 时下载固定 SHA 的提交及父提交快照；没有专门的修复 commit 或快照不可用时，按公告版本、OSV 情报和 Maven 元数据获取两份发布版本源码，也可回退到上游 release tag。发布版本对比选择修复版所在维护分支内最近的已发布稳定版本，不用较早的受影响版本线索扩大差异范围；CVE-2016-6814 对比的是 2.4.7 → 2.4.8。版本元数据缺失时不猜测版本，发布版本对比也不填充 commit SHA/URL。GitHub 全局公告地址等无效仓库线索会通过受影响组件自身 POM 的 SCM 元数据纠正。任何来源都无法提供两份源码时，Stage 2 失败，停止后续分析。

分析器解析完整文件，通过 Diff 行号定位改动的方法和构造器，再用 JavaParser Symbol Solver 生成两个版本各自的静态调用图。方法以类全名和参数类型区分，向上追踪调用者、向下追踪被调用者。Stage 3/4 接收相关子图；完整调用图单独存档。Maven 源码获取只下载受影响组件的漏洞版、修复版源码。分析范围为组件源码及 JDK 类型，不下载依赖 JAR/POM，也不执行被分析项目的构建。未解析的调用、缺失依赖和子图截取都会明确标记，静态调用图不代表运行时可达性。

相关性筛选排除仅注释、格式变化的文件。每个文件的完整 Diff 和方法标识列表始终放在同一请求内。Diff 原文的 UTF-8 总大小不超过 512 KiB 时一次发送，超过才按文件边界分批，不按文件数量拆分。单个文件的 Diff 超过 512 KiB 时独占一个请求，完整发送给 LLM 筛选。HTTP 请求还包含 JSON 转义、元数据和提示词，因此请求体会大于 Diff 原文。筛选提示词只包含调用数量，不携带完整调用链。审查未完成的文件会保留；漏洞事实核对仍使用独立的 128 KiB 转义后输入预算，超过时使用规则结果。

两份源码保存在 `patches/source/<snapshot-id>/{before,after}/`，失败、中止和重试期间保留已有快照。只有 Stage 4 的编译、启动、PoC 执行和独立 CVE 审查全部通过后才删除源码；人工上传复现成功也执行同样清理。`patches/source-manifest.json`、Diff 和调用图继续保留。恢复 Stage 3/4 时若源码已缺失，会重新执行 Stage 2 及后续阶段；只重跑 Stage 5 报告可以使用已有分析结果。

**产品漏洞检测** 仍然保留，但作为独立扫描流程存在，不计入上述 5 个分析阶段。

## API 端点

```
POST /api/analysis                      # 提交新分析任务
GET  /api/analysis                      # 任务列表
GET  /api/analysis/{cveId}              # 任务详情 + 阶段状态
GET  /api/analysis/{cveId}/stream       # SSE 实时进度
POST /api/analysis/{cveId}/rerun        # 重跑 (?fromStage=N)
POST /api/analysis/{cveId}/sync-status  # 按 workspace 文件同步 DB 状态

GET  /api/analysis/{cveId}/intelligence
GET  /api/analysis/{cveId}/patch
GET  /api/analysis/{cveId}/diff         # 返回 {diff, totalFiles, shownFiles}
GET  /api/analysis/{cveId}/code-analysis
GET  /api/analysis/{cveId}/reasoning
GET  /api/analysis/{cveId}/artifacts
GET  /api/analysis/{cveId}/report
GET  /api/analysis/{cveId}/stages/{stageNum}/json  # 获取任意阶段 JSON（1-5）

POST /api/scan                          # 提交扫描任务 (cveId + projectPath)
GET  /api/scan/{scanId}                 # 获取扫描结果
GET  /api/scan?cveId={cveId}            # 按 CVE 查询扫描记录
GET  /api/scan/{scanId}/poc             # 下载验证 PoC

GET    /api/config/llm                  # 获取 LLM 配置列表
POST   /api/config/llm                  # 新建 LLM 配置
PUT    /api/config/llm/{id}             # 更新 LLM 配置
DELETE /api/config/llm/{id}             # 删除 LLM 配置
POST   /api/config/llm/{id}/activate    # 激活 LLM 配置
POST   /api/config/llm/{id}/test        # 测试 LLM 配置
```

## Workspace 结构

```
backend/workspace/CVE-xxxx-xxxxx/
├── stages/
│   ├── 1_intelligence.json
│   ├── 2_patch.json
│   ├── 3_reasoning.json
│   ├── 4_artifacts.json
│   └── 5_report.json
├── patches/
│   ├── fix.diff
│   ├── source-manifest.json
│   ├── call-graph-before.json
│   ├── call-graph-after.json
│   └── source/<snapshot-id>/{before,after}/
├── vuln-demo/        # 生成的 Spring Boot 漏洞复现项目
├── poc/
├── report/
└── scan-{projectName}/   # 产品扫描结果
    ├── scan-result.json
    ├── trigger-chain.json
    ├── verify-exploit.py
    └── remediation.md
```

## 第 4 阶段：教学演示生成

第 4 阶段生成并验证教学演示。如果 PoC 仍未验证，第 3 阶段的 AI 推理仍可查看，流水线会在第 5 阶段生成报告前停止。

**设计理念：** 漏洞存在于库/容器本身，而非应用代码。生成的 Demo 通过配置漏洞组件来暴露其自然的漏洞代码路径，而不是在自定义控制器中模拟漏洞行为。

**当前执行方式：**
1. **计划阶段**
   - 先提交执行计划：首批文件、最小交付物、验证顺序、风险和报告策略。
2. **最小候选生成**
   - 尽量用一次 `write_files` 生成最小可运行候选：`vuln-demo`、`poc`，必要时延后 `report`。
3. **后端验证驱动修复**
   - 每次关键写入后，后端自动执行编译、启动和 PoC 验证。
   - 根据验证结果切换到编译修复、启动修复或 PoC 修复阶段。
4. **生成报告**
   - 第 4 阶段成功后，由第 5 阶段写入 `report/report.md`。

**当前关键特性：**
- 40 轮硬上限，但目标是尽量少轮数完成。
- 保留 `4_memory.json` 记录失败上下文，重跑时作为上下文提示，不直接恢复旧控制流。
- 启动前会清理同一 workspace 的残留 demo 进程，并诊断 `18080` 端口占用，避免把环境问题误当成代码问题。
- PoC 执行检查要求退出码为 0，并实际输出完整的启动、请求、响应和效果验证步骤。空脚本、只有标记没有正文、命令失败或证据被截断时，均保持未验证。
- `pocExecutionOk` 只表示执行证据完整，`pocVerified` 还要求独立审查确认 CVE 的实际效果。审查否决后重新开放修复；每次 `finish` 都重新执行验证，旧记录和 agent 自报成功不能绕过检查。人工上传也使用相同的执行与审查要求。

**版本解析：**
- Spring Boot 托管依赖（如 `tomcat-embed-core`）→ 覆盖版本属性（如 `<tomcat.version>9.0.98</tomcat.version>`）
- 非托管依赖 → 添加显式 `<dependency>` 并指定版本
- 当未明确指定版本时，从 `fixedVersion` 推导漏洞版本（如 9.0.99 → 9.0.98）

**示例输出（CVE-2025-24813）：**
- `TomcatConfig.java` — 配置 Tomcat DefaultServlet 的 `readonly=false` 和 FileStore 会话持久化
- `NoteController.java` — 正常的 CRUD REST API（与漏洞无关）
- `exploit.sh` — 向 Tomcat DefaultServlet 发送带 `Content-Range` 的 partial PUT
- `report.md` — 漏洞的教学分析

## 已验证 CVE

| CVE | 组件 | CVSS | 类型 |
|-----|------|------|------|
| CVE-2025-24813 | Apache Tomcat | 9.8 | Partial PUT RCE (CWE-44 + CWE-502) |
| CVE-2023-25330 | MyBatis-Plus | 9.8 | SQL Injection (TenantLine/DataPermission) |
| CVE-2022-22965 | Spring Framework | 9.8 | Spring4Shell RCE |
| CVE-2023-3276 | — | — | — |
| CVE-2016-1000027 | Spring Web | — | — |

## 注意事项

- 本平台仅用于本地安全教育和授权研究。
- 生成的 Demo 和 PoC 只应在本地受控环境运行。
- AI 推理需要能访问 Anthropic 或兼容 API 端点的网络环境。
- 如果使用本地中转或代理，建议将请求超时时间设为足够高，推理任务最好不少于 300 秒。
