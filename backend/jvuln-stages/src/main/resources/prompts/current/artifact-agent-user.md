Build a vulnerability reproduction environment for the following CVE.

## CVE Intelligence
{{intelligence}}

## Stage 1 Reference Code Analysis (supporting evidence)
{{reference_analysis}}

## Stage 3 Vulnerability Facts (authoritative when conflicts exist)
{{vulnerability_facts}}

## Trigger Chain (how the vulnerability is triggered)
{{trigger_chain}}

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
First call `submit_plan` with a concise execution plan. Then generate the smallest runnable candidate that can prove the vulnerable path. Batch related edits with `write_files`. Focus on getting `vuln-demo` + `poc` to actually run and verify. After each broad file batch, expect backend auto-validation and respond with the smallest repair that closes the reported gap. Use `validate_artifacts` for targeted rechecks when needed. Only call `finish` when you have either satisfied the plan or can clearly explain the remaining gap with concrete evidence.
When inspecting existing source or config files, use `read_file`. When inspecting logs, build output, or runtime traces, use `read_log`.
