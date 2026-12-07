Build a vulnerability reproduction environment for the following CVE.

## Stage 1 PoC/EXP Findings — Primary Reproduction References
{{poc_exp_findings}}

After submitting the required plan and before writing files, inspect the available PoC/EXP material above. For extracted or directly downloaded web pages (`EXTRACTED` or `FETCHED`), use the provided `contentPath` when the embedded content is truncated. Directly downloaded pages retain complete text and code formatting; their local Markdown header also identifies the complete HTML/text source if needed. For GitHub projects, read `manifestPath` first, then the relevant README, PoC/EXP, Docker, configuration, and setup files under `repositoryPath`. Base the generated lab's entry point, payload shape, prerequisites, and expected impact on concrete PoC/EXP evidence whenever available. Reconcile it with the target CVE and code facts; state any conflict explicitly instead of silently ignoring the PoC/EXP.

PoC/EXP inspection has no fixed number of turns. New successfully inspected content counts as progress; inspect as many relevant files as needed within the total turn budget. Avoid repeating unchanged reads or failed requests. Once the entry point, payload, and prerequisites are understood, generate the minimal runnable candidate.

## CVE Intelligence
{{intelligence}}

## Stage 1 Reference Code Analysis (supporting evidence)
{{reference_analysis}}

## Stage 3 Vulnerability Facts (authoritative when conflicts exist)
{{vulnerability_facts}}

## Trigger Chain (how the vulnerability is triggered)
{{trigger_chain}}

## Retained before/after source snapshots
{{source_snapshots}}

## Version-specific static call graphs
{{call_graphs}}

Use read_file to inspect the retained source paths when needed. These sources remain available until Stage 4
execution and independent CVE-specific review succeed. Static declared targets and unresolved calls are evidence
for investigation, not proof of runtime reachability. Validate the vulnerable version, never the fixed snapshot.

## Root Cause Analysis
{{root_cause}}

## Patch Diff (showing what was fixed)
{{patch_diff}}

## Affected Component
{{artifact}}

## Verification Plan
{{verification_plan}}

## Pre-existing Files (DO NOT overwrite these)
- `vuln-demo/src/main/java/com/jvuln/demo/Application.java` — standard @SpringBootApplication main class
- `vuln-demo/src/main/java/com/jvuln/demo/LabInfoController.java` — baseline `/` and `/api/lab/info` metadata endpoints
- `vuln-demo/build.sh` — runs `mvn package -DskipTests -q`
- `vuln-demo/run.sh` — runs `java -jar target/*.jar --server.port=18080`

## Editable Baseline Files
- `vuln-demo/pom.xml` — Spring Boot {{spring_boot_version}} / Java {{java_version}} baseline; update dependencies for the affected component
- `vuln-demo/src/main/resources/application.properties` — baseline config; update only for the CVE-specific vulnerable path

## Instructions
First call `submit_plan` with a concise execution plan. Then inspect the available PoC/EXP material and generate the smallest runnable candidate that can prove the vulnerable path. Batch related edits with `write_files`. Focus on getting `vuln-demo` + `poc` to actually run and verify. After each broad file batch, expect backend auto-validation and respond with the smallest repair that closes the reported gap. Use `validate_artifacts` for targeted rechecks when needed. Only call `finish` when you have either satisfied the plan or can clearly explain the remaining gap with concrete evidence.
When inspecting existing source or config files, use `read_file`. When inspecting logs, build output, or runtime traces, use `read_log`.
