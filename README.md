# JVuln Platform

JVuln Platform is a Java CVE analysis and security education platform. Given a CVE ID, it collects vulnerability intelligence, locates fixing patches, analyzes changed Java code, asks an LLM to reason about root cause and trigger chain, and generates local educational artifacts.

中文版文档：[`README.zh-CN.md`](README.zh-CN.md)

## Architecture

```
jvuln-platform/
├── backend/          # Spring Boot 2.7 (Java 8), multi-module Maven
│   ├── jvuln-app         # Application entry point + REST API
│   ├── jvuln-pipeline    # 5-stage Pipeline engine + SSE progress
│   ├── jvuln-collector   # Stage 1: intelligence collection (NVD/GHSA/OSV/Gitee)
│   ├── jvuln-patcher     # Stage 2: patch locating + Maven diff fallback
│   ├── jvuln-analyzer    # Stage 2: JavaParser static analysis + diff filtering
│   ├── jvuln-llm         # AI abstraction layer (Anthropic + OpenAI-compatible)
│   ├── jvuln-generator   # Stages 4–5: artifact and report generation
│   └── jvuln-store       # Storage layer (H2 + filesystem workspace)
├── frontend/         # Vue 3 + TypeScript + Vite + Element Plus
└── docs/             # Design documentation
```

**Storage strategy:** H2 stores task/config indexes and status. Analysis data is stored as JSON and files under `backend/workspace/CVE-xxx/`.

**Long context:** the independent [`jvuln-optchat`](backend/jvuln-optchat/README.md) module archives complete LLM exchanges per CVE and automatically adds a bounded historical view before requests. Its background summary tree supports restart recovery, tool/image archival, original-text search and expansion. It is disabled by default; set `OPTCHAT_ENABLED=true` to enable it.

## Requirements

| Component | Version |
|-----------|---------|
| Java | 8+ |
| Maven | 3.8+ |
| Node.js | 18+ |
| LLM | Anthropic API or any OpenAI-compatible endpoint |

## Quick Start

### 1. Build the backend

```bash
cd backend
mvn install -DskipTests -q
```

### 2. Start the backend

```bash
# Start from backend/ because the H2 database path depends on the working directory.
cd backend
java -jar jvuln-app/target/jvuln-app-1.0.0-SNAPSHOT.jar
```

The backend listens on `http://localhost:8080` by default.

### 3. Start the frontend

```bash
cd frontend
npm install
npm run dev
```

The frontend listens on `http://localhost:5173` by default.

### 4. Configure an LLM

Open `http://localhost:5173/settings`. The Settings page supports multiple LLM configurations and one active configuration at a time.

| Field | Description |
|-------|-------------|
| Name | Optional display name, such as `Claude Sonnet via proxy` |
| Provider | `anthropic`, `openai-compat`, `openai`, `deepseek`, or `ollama` |
| Base URL | API base URL, such as `https://api.anthropic.com` or a local proxy endpoint |
| API Key | API key for the selected provider |
| Model | Model name, such as `claude-sonnet-4-6` |

- **Activate:** make this configuration the active Pipeline LLM.
- **Test:** send a lightweight request to verify connectivity and credentials.

### Stage 1 PoC/EXP references

Stage 1 can use Tavily to find public PoC/EXP references. GitHub projects are downloaded to `references/poc-repositories/`; other public pages are extracted with MinerU and saved under `references/poc-exp/`.

Recognized security advisories are recorded as search results but are not downloaded into either Tavily archive. The separate advisory collection is unchanged.

If MinerU rejects a page, fails, or is not configured, the platform downloads the full page directly. It saves the complete HTML/text source and readable text with code formatting preserved. Downloads are limited to 8 MiB per page; oversized responses fail instead of being truncated. Stage 1 embeds a bounded preview, and Stage 4 uses `contentPath` to read the complete text. The Markdown header identifies the saved source file. If both retrieval methods fail, their errors are recorded together.

Public GitHub repositories can be accessed without a token; set `GITHUB_TOKEN` to increase the API rate limit. When starting with `./start.sh`, the script prefers a plain-text token in `.gittoken` beside the script and passes it to the backend as `GITHUB_TOKEN`. A token with read-only access to public repositories is sufficient. If the file is absent, the existing `GITHUB_TOKEN` is used; an empty file or a read failure stops startup. `.gittoken` is ignored by Git, and the script does not print the token.

### HTTP timeouts and retries

In **Settings**, use the **Proxy** panel to set the proxy type, host, and port. **HTTP Connection** and **LLM Connection** each have their own switch for using that proxy, connect and read timeouts, and retry limit. Saved values apply to new requests without restarting. The default is 3 retries (4 attempts); set it to 0 to disable retries. Transient connection errors, timeouts, and HTTP 408, 429, and 5xx responses are retried with backoff. Task creation and other writes that could be duplicated are sent once. LLM streams are not replayed once they have delivered data.

The browser uses the **HTTP Connection** retry limit for read requests and progress connections. Set the browser API timeout with `BROWSER_HTTP_TIMEOUT_MS` on the server (default: 300000 ms). For the progress stream this bounds the connection setup only.

## Frontend UI and Localization

The frontend uses an IBM Carbon-inspired dark theme: angular components, high-contrast dark surfaces, blue primary actions, and semantic status colors.

The UI is bilingual:

- Chinese resources: `frontend/src/locales/zh-CN.ts`
- English resources: `frontend/src/locales/en-US.ts`
- i18n helper: `frontend/src/i18n/index.ts`

The language switcher is in the header. The selected language is persisted in `localStorage` under `jvuln-locale`. The default language is Chinese.

## Usage Flow

1. Open `http://localhost:5173` and click **New Analysis**.
2. Enter a CVE ID, for example `CVE-2025-24813`.
3. Watch the 5-stage analysis Pipeline progress in real time through SSE.
4. After completion, review:
   - **Overview / Intelligence:** CVSS, CWE, affected artifact, source repository, and references
   - **Patch Diff:** Carbon-styled `diff2html` patch view with side-by-side and line-by-line modes
   - **Code Analysis:** JavaParser method analysis and CWE pattern matches
   - **AI Reasoning:** trigger chain, root cause, exploitability, fix assessment, and detection points
   - **Stage Logs:** per-stage status and error messages
5. Optionally, run **Product Scan** to check your own Java project against the analyzed vulnerability.

## 5-stage Analysis Pipeline

| Stage | Name | Description |
|-------|------|-------------|
| 1 | Intelligence Collection | Collect CVE data from NVD, GHSA, OSV, Gitee, Maven, and references, then backfill source repo, artifact, and affected-version clues |
| 2 | Patch Analysis | Locate the fix, analyze relevant Java changes, and reconcile patch evidence with advisory claims into `vulnerabilityFacts` |
| 3 | AI Reasoning | Use the Stage 2 facts to explain the root cause, impact, fix, and detection points |
| 4 | Artifact Generation | Generate the educational demo and validate its build, startup, and PoC separately |
| 5 | Report Generation | Write the analysis report from the previous stages |

The analysis Pipeline supports resume and rerun. Completed stages can be loaded from workspace files, and `fromStage` can force rerun from a selected stage.

Stage 1 also searches Gitee issues and can recover `sourceRepo`, `artifactId`, and `affectedTo` from NVD CPE data, reference URLs, and advisory text. Stage 2 can continue from partial Maven coordinates, infer `groupId` from Maven Search when only `artifactId` is known, and re-run deterministic strategies after AI returns enriched repo/version hints. Stage 2 reconciles patch evidence into `vulnerabilityFacts`, so later stages can correct inaccurate or conflicting CVE titles and descriptions.

Every Stage 2 patch strategy must obtain complete before/after Java sources. Commit-based paths download immutable commit and parent snapshots. When no dedicated fix commit exists or its snapshots are unavailable, source acquisition falls back to published versions using advisory versions, OSV and Maven metadata, or upstream release tags. Release comparisons select the closest stable published predecessor in the fixed release's maintenance branch; an older affected-version hint does not widen the diff. For CVE-2016-6814 this is 2.4.7 → 2.4.8. Missing version metadata does not trigger guessed versions, and release comparisons do not populate commit SHA/URL fields. Invalid repository hints such as global GitHub advisory URLs are corrected using the affected component's own Maven POM SCM metadata. If neither source route provides both versions, Stage 2 fails and stops subsequent analysis.

Complete files are parsed with JavaParser; diff line coordinates identify changed methods/constructors and Symbol Solver builds a separate static call graph for each version. Qualified method signatures distinguish overloads. Related callers and callees are passed to Stages 3/4, while full graphs remain archived. Maven source acquisition downloads only the affected component's vulnerable/fixed sources. Analysis uses component sources and JDK types without downloading dependency JARs/POMs or executing project builds. Unresolved calls, missing dependencies and bounded subgraphs are explicit evidence gaps; static declared targets do not prove runtime reachability.

Comment/format-only changes are excluded from relevance review. Each file's complete diff and method identity list stay in one request. Relevance review uses one batch when the total raw UTF-8 diff content is at most 512 KiB; larger inputs are packed at file boundaries, without a file-count limit. A single file whose diff exceeds 512 KiB is sent whole in its own request for LLM relevance review. JSON escaping, metadata and prompts add to the HTTP request size. The relevance prompt includes call counts instead of complete call chains. Files with incomplete reviews are retained. Fact reconciliation inputs above the separate 128 KiB encoded-input budget fall back to rule-based facts.

Sources remain under `patches/source/<snapshot-id>/{before,after}/` across failures, cancellations and retries. They are deleted only after Stage 4 build, startup, PoC execution and independent CVE-specific review succeed, including successful manual reproductions. The source manifest, diff and call graphs remain available. Resuming Stage 3/4 without retained sources rebuilds Stage 2 and later stages; report-only Stage 5 reruns can use archived analysis.

**Product Vulnerability Detection** is still available, but it is a separate scan workflow rather than one of the 5 analysis stages above.

## API Endpoints

```
POST /api/analysis                      # Submit a new analysis task
GET  /api/analysis                      # List tasks
GET  /api/analysis/{cveId}              # Task detail + stage status
GET  /api/analysis/{cveId}/stream       # SSE progress stream
POST /api/analysis/{cveId}/rerun        # Rerun (?fromStage=N)
POST /api/analysis/{cveId}/sync-status  # Sync DB status from workspace files

GET  /api/analysis/{cveId}/intelligence
GET  /api/analysis/{cveId}/patch
GET  /api/analysis/{cveId}/diff         # Returns {diff, totalFiles, shownFiles}
GET  /api/analysis/{cveId}/code-analysis
GET  /api/analysis/{cveId}/reasoning
GET  /api/analysis/{cveId}/artifacts
GET  /api/analysis/{cveId}/report
GET  /api/analysis/{cveId}/stages/{stageNum}/json  # Fetch raw JSON for any stage (1-5)

POST /api/scan                          # Submit a scan task (cveId + projectPath)
GET  /api/scan/{scanId}                 # Get scan result
GET  /api/scan?cveId={cveId}            # List scans by CVE
GET  /api/scan/{scanId}/poc             # Download verification PoC

GET    /api/config/llm                  # List LLM configurations
POST   /api/config/llm                  # Create an LLM configuration
PUT    /api/config/llm/{id}             # Update an LLM configuration
DELETE /api/config/llm/{id}             # Delete an LLM configuration
POST   /api/config/llm/{id}/activate    # Activate an LLM configuration
POST   /api/config/llm/{id}/test        # Test an LLM configuration
```

## Workspace Layout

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
├── vuln-demo/        # Generated Spring Boot reproduction project
├── poc/
├── report/
└── scan-{projectName}/   # Product scan results
    ├── scan-result.json
    ├── trigger-chain.json
    ├── verify-exploit.py
    └── remediation.md
```

## Stage 4: Education Lab Generation

Stage 4 generates and validates the educational demo. If the PoC remains unverified, the Stage 3 reasoning is still available, and the pipeline stops before Stage 5 writes the report.

**Design Philosophy:** The vulnerability lives in the library/container, not in application code. Generated demos configure the vulnerable component to expose its natural code path, rather than simulating vulnerability behavior in custom controllers.

**Current execution model:**
1. **Plan first**
   - The agent submits an execution plan covering first-batch files, minimal deliverables, validation order, risks, and report strategy.
2. **Generate a minimal runnable candidate**
   - The preferred path is one broad `write_files` batch for the smallest runnable `vuln-demo` + `poc`.
3. **Backend validation drives repairs**
   - After key writes, the backend automatically validates compile, startup, and PoC behavior.
   - The backend then narrows the next step to compile fix, startup fix, or PoC fix.
4. **Generate the report**
   - On successful completion of Stage 4, Stage 5 writes `report/report.md`.

**Current Stage 4 behavior:**
- Hard cap of 40 turns, but optimized to finish in as few real turns as possible.
- `4_memory.json` preserves failure context across reruns, but reruns start with a fresh turn budget.
- Before startup validation, the backend cleans up stale demo processes in the same workspace and diagnoses port `18080` conflicts explicitly.
- PoC execution checks require exit 0 and complete observed startup/request/response/verify steps. Empty scripts, marker-only output, failed commands, and truncated evidence remain unverified.
- `pocExecutionOk` means execution evidence is complete; `pocVerified` additionally requires independent CVE-specific review. Reviewer rejection is honored and reopens repairs. Every `finish` runs fresh validation; prior attempts and agent success claims cannot bypass it. Manual uploads use the same execution and review requirements.

**Version Resolution:**
- Spring Boot managed dependencies (e.g., `tomcat-embed-core`) → override version property (e.g., `<tomcat.version>9.0.98</tomcat.version>`)
- Non-managed dependencies → add explicit `<dependency>` with version
- Derives vulnerable version from `fixedVersion` when not explicit (e.g., 9.0.99 → 9.0.98)

**Example Output (CVE-2025-24813):**
- `TomcatConfig.java` — Configures Tomcat DefaultServlet with `readonly=false` and FileStore session persistence
- `NoteController.java` — Normal CRUD REST API (not vulnerability-related)
- `exploit.sh` — Sends partial PUT with `Content-Range` to Tomcat's DefaultServlet
- `report.md` — Educational analysis of the vulnerability

## Verified CVEs

| CVE | Component | CVSS | Type |
|-----|-----------|------|------|
| CVE-2025-24813 | Apache Tomcat | 9.8 | Partial PUT RCE (CWE-44 + CWE-502) |
| CVE-2023-25330 | MyBatis-Plus | 9.8 | SQL Injection (TenantLine/DataPermission) |
| CVE-2022-22965 | Spring Framework | 9.8 | Spring4Shell RCE |
| CVE-2023-3276 | — | — | — |
| CVE-2016-1000027 | Spring Web | — | — |

## Notes

- This platform is intended for local security education and authorized research only.
- Generated demos and PoCs should only be run in local controlled environments.
- LLM reasoning requires network access to Anthropic or a compatible API endpoint.
- If using a local relay/proxy, set its request timeout high enough for reasoning tasks, preferably at least 300 seconds.
