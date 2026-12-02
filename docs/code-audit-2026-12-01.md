# jvuln-platform 代码审计报告（2026-12-01）

审计范围：`backend/jvuln-utils`、`backend/jvuln-tracer`、`backend/jvuln-stages`、`backend/jvuln-app`、`backend/jvuln-optchat`、`frontend/src`（不含 `node_modules`、`target`、`workspace`）。

方法：三个并行审计 + grep 逐条复核。**下方每一条主要发现均已在源码中用 grep/逐行阅读二次验证过**，标注了文件与行号，可直接核对。个别来自单一来源、未逐行复核的发现标记为「待复核」。

代码规模：jvuln-utils 5,620 行 / jvuln-tracer 400 行 / jvuln-stages 14,407 行 / jvuln-app 2,119 行 / jvuln-optchat 1,286 行（均为 src/main Java）。

---

## 一、死代码 / 无用代码

### 1.1 `ArtifactGenStage.copyField` — 从未被调用的私有方法

- `backend/jvuln-stages/src/main/java/com/jvuln/generator/ArtifactGenStage.java:645`
- 该类第 23 行已 `import static com.jvuln.generator.ArtifactGenUtils.copyField`，类内所有 `copyField(...)` 调用都解析到静态导入版本；私有实例方法（645–648）没有任何调用点。纯死代码，连同后面的连续空行一并删除。

### 1.2 `ArtifactGenStage` 残留的空 section 注释

- `ArtifactGenStage.java:578–581`：「LLM Call with Retry」分节注释存在，但重试逻辑已提取到 `LlmHelper.chatWithRetry()`，注释下已无对应代码。

### 1.3 `GeneratorConstants` 中央常量集中化是半途而废的

`backend/jvuln-stages/src/main/java/com/jvuln/generator/GeneratorConstants.java` 定义了全套常量，但各类并未改用它，而是各自再定义同名私有常量：

| GeneratorConstants 常量 | 中央值 | 实际生效的本地定义 | 结果 |
|---|---|---|---|
| `COMPILE_TIMEOUT_SECONDS` (36) | 120 | `ValidationEngine.COMPILE_TIMEOUT = 120` (26) | 中央版本 0 引用 |
| `STARTUP_WAIT_SECONDS` (39) | 30 | `ValidationEngine.STARTUP_WAIT = 30` (27) | 中央版本 0 引用 |
| `COMMAND_TIMEOUT_SECONDS` (42) | 60 | `ValidationEngine` 同款 | 中央版本 0 引用 |
| `CONTEXT_COMPACT_CHAR_LIMIT` (74) | 90,000 | `ContextBuilder` 私有同名常量 = **800,000** (24) | **值差 10 倍**，中央版本误导 |
| `CONTEXT_DIFF_LIMIT` (83) | 16,000 | `ContextBuilder` = 240,000 (25) | 值差 15 倍 |
| `TRANSCRIPT_ENTRY_LIMIT` (86) | 60,000 | `ContextBuilder` = 100,000 (26) | 值不一致 |
| `MAX_REVIEW_REVISIONS` (20) | 4 | `ReviewEngine:29` 私有 = 4 | 重复定义 |
| `REVIEW_HISTORY_ITEMS` (58) | 6 | `LlmHelper:20` 私有 = 6 | 重复定义 |
| `MEMORY_RECORD_LIMIT` (66) | 8 | `AttemptMemory:11` 私有 = 8 | 重复定义 |

grep 验证：`COMPILE_TIMEOUT_SECONDS`、`STARTUP_WAIT_SECONDS`、`COMMAND_TIMEOUT_SECONDS`、`PROCESS_OUTPUT_BUFFER_SIZE`、`OUTPUT_TRUNCATE_SIZE`、`REVIEW_FILE_SNIPPET_SIZE`、`MEMORY_OUTPUT_TRUNCATE_SIZE` 在 GeneratorConstants 之外**零引用**。`CONTEXT_COMPACT_CHAR_LIMIT` 等在 ContextBuilder 中的命中是它自己的私有常量，不是引用中央版本。

风险：中央常量与本地值不一致（尤其 90,000 vs 800,000），后来者若按 `GeneratorConstants` 改值会毫无效果。**建议**：让各类实际引用中央常量并删除本地重复定义，或删掉从未生效的中央条目，二选一。

### 1.4 前端脚手架残留

- `frontend/src/components/HelloWorld.vue` — 全 `src/` 无任何 import（grep 验证）。
- `frontend/src/assets/hero.png`（13 KB）、`vite.svg`（8.7 KB）、`vue.svg` — 仅被 HelloWorld.vue 引用，可随文件一并删除。

### 1.5 未被外部使用的 public 方法

- `backend/jvuln-utils/.../util/Utf8Text.java:31` — `tail(String, int)` 仅被同文件 `cap()` 调用，可降为 private（若非有意作为公共 API）。
- `backend/jvuln-app/.../pipeline/PipelineConstants.java:85` — `isValidStage(int)` 仅测试调用；生产代码 `AnalysisController.java:249` 用字面量 `stageNum < 1 || stageNum > 5` 绕过了它。

---

## 二、重复代码（可函数化）

### 2.1 `stripMarkdownFence` / `stripFence` — 已验证 7 处私有实现 + 1 处公共实现

公共版 `ArtifactGenUtils.stripMarkdownFence`（`generator/ArtifactGenUtils.java:87`）已存在，但下列 7 处各自实现了同一功能（剥离 LLM 输出的 ` ```json ... ``` ` 栅栏）：

| 文件 | 行号 | 方法 |
|---|---|---|
| `generator/LlmHelper.java` | 111 | `stripMarkdownFence` |
| `reasoning/ReasoningStage.java` | 221 | `stripMarkdownFence` |
| `generator/JavaProfileResolver.java` | 117 | `stripMarkdownFence`（regex 变体，行为略有差异） |
| `generator/report/ReportGenerationStage.java` | 163 | `stripMarkdownFence` |
| `collector/ArticleClassifier.java` | 306 | `stripFence` |
| `collector/LinkContentAnalyzer.java` | 125 | `stripFence` |
| `patcher/analyzer/AnalysisRelevanceFilter.java` / `DiffRelevanceFilter.java` | 272 / 220 | 内联 `replaceAll("(?s)^```...")` 变体 |

**建议**：按 AGENTS.md「两处以上即入 jvuln-utils」的规则，将统一版本下沉到 `jvuln-utils`（如 `LlmOutputUtils.stripFence`），全库替换；`JavaProfileResolver` 的 regex 变体需先对齐行为。

### 2.2 `extractJsonObject`（平衡大括号提取首个 JSON 对象）— 3 处私有 + LlmHelper 同逻辑

| 文件 | 行号 |
|---|---|
| `patcher/strategy/AiPatchSearchStrategy.java` | 352 |
| `collector/PatchCommitInferer.java` | 225（源码注释自认 "Same logic as AiPatchSearchStrategy.extractJsonObject"） |
| `patcher/analyzer/VulnerabilityFactResolver.java` | 335 |
| `generator/LlmHelper.java` | 86 `parseJsonObject` + 128 `findJsonObjectEnd`（同逻辑） |

**建议**：与 stripFence 一起进 `LlmOutputUtils`，两者总配合使用。

### 2.3 GitHub API WebClient 构建 — 8 处逐字重复（grep `api.github.com` 验证）

以下 8 个类的构造函数中重复同一段：`baseUrl("https://api.github.com") + maxInMemorySize(5MB) + RequestLogContext.webRequestFilter() + User-Agent "JVuln-Platform/1.0" + Bearer token`：

`patcher/strategy/GhsaCommitStrategy`、`AiPatchSearchStrategy`、`RefCommitStrategy`、`CveCommitSearchStrategy`、`collector/ReferenceEnricher`、`collector/GitHubProjectDownloader`、`collector/PatchCommitInferer`、`collector/source/GhsaSource`。

**建议**：`jvuln-utils/llm/util/HttpUtil` 已有 `client(...)` 封装，新增 `githubClient(String token)` 工厂方法即可消除全部 8 处。

### 2.4 `copyField`（JsonNode → ObjectNode 字段复制）— 公共版已存在，4 处私有重复

公共版 `ArtifactGenUtils.copyField:163` 已被 `StageDataExtractor` static-import 使用，但：

- `generator/report/DataExtractor.java:172`
- `patcher/analyzer/VulnerabilityFactResolver.java:316`（改名为 `copy`）
- `reasoning/ReasoningStage.java:215`（被 99–108 行密集调用）
- `generator/ArtifactGenStage.java:645`（即 1.1 的死代码）

**建议**：除死代码直接删除外，其余三处 static-import 公共版即可。

### 2.5 `report.DataExtractor` 与 `generator.StageDataExtractor` — 两个近乎重复的 Spring Bean

| 方法 | DataExtractor | StageDataExtractor |
|---|---|---|
| `extractDiff` | 37 | 62（相同） |
| `extractVulnerabilityFacts` | 59 | 78（相同） |
| `extractTriggerChain` | 87 | 85（相同） |
| `extractRootCause` | 99 | 91（相同） |
| `extractArtifact` | 117 | 103（相同） |
| `trimIntelligence` | 132 | 36（近似，字段略有差异） |

各自独有：DataExtractor 多 `extractExecutionEvidence`、`extractJsonString`；StageDataExtractor 多 `extractReferenceAnalysis`、`extractPocExpFindings`、`extractTraceTarget`。**建议**：合并为一个 `StageDataExtractor`，`ReportGenerationStage` 改为注入它。

### 2.6 jvuln-utils LlmCaller 家族内部重复

- `valueOrEmpty(String)`：`ChatCaller.java:305` 与 `MessagesCaller.java:231` 完全相同，且与 `ValueUtils.text(String)` 语义一致 → 删两处，改调 `ValueUtils.text`。
- `collectText(List<ContentBlock>)`：`MessagesCaller.java:221` 与 `ResponsesCaller.java:213` 逐行相同 → 提升到 `AbstractLlmCaller`。
- `addTools` 中 `toolChoice` 判断：`ChatCaller:145` 与 `ResponsesCaller:117` 逐字相同 → 提取。
- `AbstractLlmCaller.truncate` (170–175) 与 `ValueUtils.limit` 功能相近（差异：是否追加 `...`）→ 在 `ValueUtils` 加带后缀重载后委托。

### 2.7 其他 jvuln-stages 重复

- `abbreviate`（截断 + `...`）：`VulnerabilityFactResolver:330`、`AnalysisRelevanceFilter:382` → 用 `ValueUtils.limit` 后缀重载替代。
- `shortName`（路径取末段）：`PatchAnalysisStage:307` 与 `AnalysisRelevanceFilter:397` 一字不差。
- `ArtifactGenUtils.truncate/truncateHead/singleLine` 与 `ValueUtils.limit`/`Utf8Text.flat` 重叠 → 至少在内部委托 jvuln-utils。
- `ContextBuilder:273,304`、`WorkspaceSkeletonGenerator:200`、`SkeletonWriter:137` 直接 `Files.write`，而 `jvuln-utils/AtomicFiles.write` 已提供原子写 → 替换。
- `new ObjectMapper()` 出现在 4 个 Spring @Component 内部（`AiPatchSearchStrategy:42`、`DiffRelevanceFilter:54`、`PatchAnalysisStage:54`、`ArticleClassifier:53`），游离于 `JacksonConfig` 统一配置之外 → 改构造器注入。

### 2.8 jvuln-app

- `AnalysisController`：`GET /{cveId}/reasoning` (205–207) 与 `GET /{cveId}/code-analysis` (255–257) 都返回 `readStageJson(cveId, 3)`，同一数据、两个 URL（若为前端兼容保留，建议注释说明）。
- 同文件 187/192/207/212 行硬编码阶段号 1–4，249 行硬编码 1–5 范围，未用 `PipelineConstants` 常量与 `isValidStage()`。
- `AnalysisQueryService.stringValue` (298–300) 与 `ValueUtils.text` 近似重复。

### 2.9 前端

- `cvssTag`/`statusClass` 阈值映射在 `Dashboard.vue` 与 `AnalysisDetail.vue` 各写一份（阈值 9/7/4 相同）→ 提取 `src/utils/severity.ts`。
- `AnalysisDetail.vue` 内 `downloadAllArtifacts`(463) 与 `downloadReport`(476) 重复 `createObjectURL → a.click → revoke` 流程 → 提取 `triggerDownload(blob, filename)`。
- `Settings.vue` 三个 CRUD 区块（LLM / Java Profile / Proxy）重复 loading/try-catch/ElMessage 模板 → 提取 `loadingWrapper` 之类的最小封装。
- `Logs.vue:3` 直接 `import { isAxiosError } from 'axios'`，是全项目唯一视图层直接依赖 axios 的地方 → 移到 `api/http.ts`。

### 2.10 jvuln-optchat（轻微）

- `OptChatMemory.prompt(String cveId, JsonNode)` 的 `cveId` 参数与 `store.cveId()` 冗余。
- `OptChatView.size()` 与 `OptChatMemory.render()` 各自硬编码 `<chat>` 帧开销字节数，改标签格式时会静默失配 → 提取共享常量。
- 其余（`JsonlFile`、`AtomicFiles`、`BoundedCache`、`TextSearch`、`Utf8Text`、`ContentHash`）均正确委托 jvuln-utils，无重复实现。

---

## 三、安全相关发现

**路径校验缺少符号链接防护**（`normalize() + startsWith()` 可被符号链接绕过）：

- `backend/jvuln-app/.../service/AnalysisQueryService.java:116–120` `resolveArtifactFile`
- `backend/jvuln-utils/.../store/WorkspaceManager.java:155–158`（write）、165–168（read）`*ReferenceImage`

而带 `toRealPath()` 防护的 `SafePathResolver.resolveExistingUnder()`（`jvuln-utils/util/SafePathResolver.java:13`）就在同一代码库中，且 `AgentToolExecutor` 已在使用。**建议**：上述三处改用 `SafePathResolver`，同时消除重复和漏洞窗口。（`AgentToolExecutor.java:45,57` 为正确用法的参照。）

另有：`ConfigController.validateJavaHomePath` (229–265) 是 30 行业务校验，应下沉 service/`JavaProfileUtils`。

---

## 四、正面确认（无问题项）

- jvuln-tracer（400 行）未发现冗余。
- 前端所有网络请求均经 `api/index.ts`，无绕过 api 层的调用（`isAxiosError` 除外，见 2.9）。
- `PublicUrlPolicy` 的 SSRF 防护（公网地址白名单校验）实现完整，collector 各类通过它获取 URL。
- AGENTS.md 约束（文件 <80 KB、函数 <256 行）全部满足。

## 五、建议实施顺序

1. 删除死代码：`ArtifactGenStage` 死方法与空注释、`GeneratorConstants` 零引用常量、`HelloWorld.vue` + 三个资产（零风险）。
2. `jvuln-utils` 新增 `LlmOutputUtils`（stripFence + extractJsonObject），全库替换 10+ 处私有实现。
3. `HttpUtil.githubClient(token)` 统一 8 处 WebClient 构建。
4. 路径校验三处换 `SafePathResolver`（安全收益）。
5. 合并 `DataExtractor`/`StageDataExtractor`；LlmCaller 家族去重；常量集中化二选一收尾。
6. 前端提取 severity / 下载 / loading 工具。

---

*审计执行：Claude (claude-opus-5-5)，三个并行子审计 + grep 逐条复核。发现按文件:行号标注，便于逐条验证。*
