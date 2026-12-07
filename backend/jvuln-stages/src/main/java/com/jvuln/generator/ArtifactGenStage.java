package com.jvuln.generator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.llm.LlmRequest;
import com.jvuln.llm.LlmResponse;
import com.jvuln.llm.LlmPromptStage;
import com.jvuln.llm.PromptRegistry;
import com.jvuln.pipeline.model.PipelineContext;
import com.jvuln.pipeline.model.StageResult;
import com.jvuln.pipeline.stage.Stage;
import com.jvuln.generator.workspace.WorkspaceFileRenderer;
import com.jvuln.store.JavaProfileRepository;
import com.jvuln.store.entity.JavaProfile;

import static com.jvuln.generator.ArtifactGenUtils.normalizeList;
import static com.jvuln.generator.ArtifactGenUtils.readList;
import static com.jvuln.generator.ArtifactGenUtils.truncate;
import static com.jvuln.generator.ArtifactGenUtils.truncateHead;
import static com.jvuln.generator.ArtifactGenUtils.singleLine;
import static com.jvuln.generator.ArtifactGenUtils.shellQuote;
import static com.jvuln.generator.ArtifactGenUtils.copyField;
import static com.jvuln.generator.ArtifactGenUtils.toolDefNames;
import static com.jvuln.generator.ArtifactGenUtils.toolUseNames;
import static com.jvuln.generator.ArtifactGenUtils.extractJsonString;
import static com.jvuln.generator.GeneratorConstants.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Component
public class ArtifactGenStage implements Stage {

    private static final Logger log = LoggerFactory.getLogger(ArtifactGenStage.class);

    private static final Set<String> COMMAND_WHITELIST = new HashSet<>(Arrays.asList(
            "curl", "wget", "grep", "cat", "ls", "find", "head", "tail",
            "bash", "test", "echo", "java", "mvn", "wc", "sort", "uniq",
            "chmod", "mkdir", "pwd", "diff", "file", "xxd", "base64", "sha256sum", "md5sum"
    ));

    private final PromptRegistry promptRegistry;
    private final ObjectMapper mapper;
    private final JavaProfileRepository javaProfileRepo;
    private final WorkspaceFileRenderer fileRenderer;
    private final AgentToolExecutor toolExecutor;
    private final AgentPhaseEngine phaseEngine;
    private final LlmHelper llmHelper;
    private final ValidationEngine validationEngine;
    private final ReviewEngine reviewEngine;
    private final AttemptMemoryManager memoryManager;
    private final SkeletonWriter skeletonWriter;
    private final ContextBuilder contextBuilder;
    private final ToolDefinitionBuilder toolDefinitionBuilder;
    private final StageDataExtractor dataExtractor;
    private final JavaProfileResolver javaProfileResolver;

    public ArtifactGenStage(PromptRegistry promptRegistry, ObjectMapper mapper,
                            JavaProfileRepository javaProfileRepo,
                            WorkspaceFileRenderer fileRenderer,
                            AgentToolExecutor toolExecutor,
                            AgentPhaseEngine phaseEngine,
                            LlmHelper llmHelper,
                            ValidationEngine validationEngine,
                            ReviewEngine reviewEngine,
                            AttemptMemoryManager memoryManager,
                            SkeletonWriter skeletonWriter,
                            ContextBuilder contextBuilder,
                            ToolDefinitionBuilder toolDefinitionBuilder,
                            StageDataExtractor dataExtractor,
                            JavaProfileResolver javaProfileResolver) {
        this.promptRegistry = promptRegistry;
        this.mapper = mapper;
        this.javaProfileRepo = javaProfileRepo;
        this.fileRenderer = fileRenderer;
        this.toolExecutor = toolExecutor;
        this.phaseEngine = phaseEngine;
        this.llmHelper = llmHelper;
        this.validationEngine = validationEngine;
        this.reviewEngine = reviewEngine;
        this.memoryManager = memoryManager;
        this.skeletonWriter = skeletonWriter;
        this.contextBuilder = contextBuilder;
        this.toolDefinitionBuilder = toolDefinitionBuilder;
        this.dataExtractor = dataExtractor;
        this.javaProfileResolver = javaProfileResolver;
    }

    @Override
    public int number() { return 4; }

    @Override
    public String name() { return "Artifact Generation"; }

    @Override
    public StageResult execute(PipelineContext ctx) throws Exception {
        ctx.reportProgress("Starting agent-based artifact generation");
        Stage4Inputs inputs = prepareStageInputs(ctx);

        Path cvePath = ctx.getWorkspaceManager().getCvePath(ctx.getCveId());
        AgentContext agentCtx = new AgentContext(cvePath, ctx);
        agentCtx.setToolExecutor(toolExecutor);
        agentCtx.verificationPlan = inputs.verificationPlan;
        agentCtx.javaProfile = inputs.javaProfile;
        agentCtx.traceTarget = inputs.traceTarget;
        Path checkpointFile = cvePath.resolve("stages/4_checkpoint.json");
        Path memoryFile = cvePath.resolve("stages/4_memory.json");

        try {
            AgentSession session = initializeAgentSession(ctx, inputs, agentCtx,
                    cvePath, checkpointFile, memoryFile);
            List<LlmRequest.Message> messages = initializeMessages(session.userPrompt);
            int emptyResponses = 0;

            for (int turn = 0; turn < MAX_AGENT_TURNS; turn++) {
                if (ctx.isCancelled()) {
                    log.info("Stage 4 cancelled by user at turn {}", turn + 1);
                    agentCtx.turns = turn + 1;
                    saveCheckpoint(cvePath, agentCtx, "用户中止");
                    memoryManager.persistAttemptMemory(session.memoryFile, agentCtx, "paused", "用户中止");
                    Map<String, Object> output = agentCtx.buildOutput();
                    output.put("status", "paused");
                    output.put("pauseReason", "用户中止");
                    output.put("pausedAtTurn", turn + 1);
                    ctx.getWorkspaceManager().writeStageData(ctx.getCveId(), 4, output);
                    ctx.reportProgress("Agent cancelled by user");
                    return StageResult.failure(4, name(), "Agent cancelled by user");
                }
                ctx.reportProgress("Agent turn " + (turn + 1));
                log.info("Agent turn {}/{} phase={} plan={} validation={}",
                        turn + 1, MAX_AGENT_TURNS, agentCtx.phase,
                        agentCtx.executionPlan != null,
                        agentCtx.lastValidation == null ? "none" : agentCtx.lastValidation.summary());

                // Inject urgency reminder when nearing the turn limit
                int remaining = MAX_AGENT_TURNS - turn;
                if (remaining == 10) {
                    messages.add(LlmRequest.Message.user(
                            "NOTICE: 10 turns remain. If the PoC is not yet verified, make one final targeted fix "
                            + "or call finish with the remaining_gap. Do not start new approaches."));
                    contextBuilder.appendTranscript(agentCtx, "directive", turn + 1, "NOTICE: 10 turns remain.");
                }

                int prevCompactions = agentCtx.compactionCount;
                contextBuilder.compactMessagesIfNeeded(messages, agentCtx, "before_turn_" + (turn + 1));
                boolean freshContext = turn == 0 || agentCtx.compactionCount > prevCompactions;
                String contextPacket = contextBuilder.buildContextPacket(agentCtx, turn + 1, MAX_AGENT_TURNS, freshContext);
                messages.add(LlmRequest.Message.user(contextPacket));
                contextBuilder.appendTranscript(agentCtx, "context_packet", turn + 1, contextPacket);

                List<LlmRequest.ToolDef> tools = toolDefinitionBuilder.buildToolDefinitions(agentCtx);
                LlmResponse response;
                try {
                    long llmStart = System.currentTimeMillis();
                    log.info("Agent LLM request: turn={} phase={} tools={} messages={}",
                            turn + 1, agentCtx.phase, toolDefNames(tools), messages.size());
                    response = llmHelper.chatWithRetry(ctx,
                            LlmRequest.agent(LlmPromptStage.ARTIFACT_GENERATION, session.taskPrompt, messages, tools), 3);
                    log.info("Agent LLM response: turn={} phase={} durationMs={} finishReason={} text='{}' toolUses={}",
                            turn + 1, agentCtx.phase, System.currentTimeMillis() - llmStart,
                            response.getFinishReason(), contextBuilder.responsePreview(response), toolUseNames(response.getToolUses()));
                } catch (Exception e) {
                    // LLM call failed after all retries — save checkpoint and return a failed stage with persisted pause state
                    boolean cancelled = ctx.isCancelled() || Thread.currentThread().isInterrupted();
                    boolean interrupted = Thread.currentThread().isInterrupted();
                    if (interrupted) Thread.interrupted();
                    String errMsg = cancelled ? "用户中止"
                            : (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
                    try {
                        log.warn("Agent paused at turn {} due to LLM error: {}", turn + 1, errMsg);
                        agentCtx.turns = turn + 1;
                        saveCheckpoint(cvePath, agentCtx, errMsg);
                        memoryManager.persistAttemptMemory(session.memoryFile, agentCtx, "paused", errMsg);
                        Map<String, Object> output = agentCtx.buildOutput();
                        output.put("status", "paused");
                        output.put("pauseReason", errMsg);
                        output.put("pausedAtTurn", turn + 1);
                        ctx.getWorkspaceManager().writeStageData(ctx.getCveId(), 4, output);
                        ctx.reportProgress(cancelled ? "Agent cancelled by user" : "Agent paused: " + errMsg);
                        return StageResult.failure(4, name(), cancelled
                                ? "Agent cancelled by user" : "Agent paused: " + errMsg);
                    } finally {
                        if (interrupted) Thread.currentThread().interrupt();
                    }
                }

                messages.add(LlmRequest.Message.assistantWithBlocks(response.getContentBlocks()));
                contextBuilder.appendTranscript(agentCtx, "assistant", turn + 1, contextBuilder.buildAssistantEvent(response));

                if (!response.hasToolUse()) {
                    log.info("Agent returned no tool calls: text='{}'", contextBuilder.responsePreview(response));
                    agentCtx.turns = turn + 1;
                    phaseEngine.updateProgressGuard(agentCtx);
                    if (agentCtx.abortReason != null) {
                        ctx.reportProgress(agentCtx.abortReason);
                        break;
                    }
                    emptyResponses++;
                    if (emptyResponses >= MAX_EMPTY_AGENT_RESPONSES
                            && agentCtx.phase != AgentPhase.PLAN && agentCtx.phase != AgentPhase.GENERATE_MINIMAL) {
                        ValidationResult forcedValidation = validationEngine.validateArtifacts(agentCtx, "full");
                        agentCtx.recordValidation(forcedValidation);
                        agentCtx.phase = phaseEngine.nextPhaseAfterValidation(agentCtx, forcedValidation, remaining - 1);
                        agentCtx.lastDirective = phaseEngine.buildPhaseDirective(agentCtx, forcedValidation);
                        String directive = "The backend validator was triggered because you stopped using tools.\n"
                                + phaseEngine.renderPhaseDirective(agentCtx.lastDirective);
                        messages.add(LlmRequest.Message.user(directive));
                        contextBuilder.appendTranscript(agentCtx, "directive", turn + 1, directive);
                        continue;
                    }
                    if (turn + 1 >= MAX_AGENT_TURNS) {
                        break;
                    }
                    String directive = agentCtx.executionPlan == null
                            ? "Your last response did not invoke any tool. Submit an execution plan with submit_plan first."
                            : phaseEngine.renderPhaseDirective(phaseEngine.currentDirective(agentCtx));
                    messages.add(LlmRequest.Message.user(directive));
                    contextBuilder.appendTranscript(agentCtx, "directive", turn + 1, directive);
                    continue;
                }
                emptyResponses = 0;

                List<LlmRequest.ContentBlock> toolResults = new ArrayList<>();
                boolean finished = false;
                boolean wroteVulnDemo = false;
                boolean wrotePoc = false;
                boolean ranValidation = false;
                boolean finishProcessed = false;
                AgentPhase phaseBeforeTurn = agentCtx.phase;

                for (LlmRequest.ContentBlock block : response.getToolUses()) {
                    String toolName = block.getToolName();
                    if (finishProcessed) {
                        toolResults.add(LlmRequest.ContentBlock.toolResultError(block.getToolUseId(),
                                "finish() already reviewed this batch. Follow its feedback in the next turn before taking another action."));
                        continue;
                    }
                    log.info("Agent tool call: turn={} phase={} tool={} input={}",
                            turn + 1, agentCtx.phase, toolName, contextBuilder.summarizeToolInput(toolName, block.getToolInput()));
                    if (!phaseEngine.isToolAllowed(agentCtx.phase, toolName)) {
                        String error = "Tool '" + toolName + "' is not available in phase " + agentCtx.phase.name()
                                + ". " + phaseEngine.renderPhaseDirective(phaseEngine.currentDirective(agentCtx));
                        log.warn("Agent tool rejected: turn={} phase={} tool={} reason={}",
                                turn + 1, agentCtx.phase, toolName, singleLine(error, 300));
                        toolResults.add(LlmRequest.ContentBlock.toolResultError(block.getToolUseId(), error));
                        continue;
                    }
                    if (phaseEngine.requiresExecutionPlan(toolName) && agentCtx.executionPlan == null) {
                        String error = "Execution plan required first. Call submit_plan before any file writes.";
                        log.warn("Agent tool rejected: turn={} phase={} tool={} reason={}",
                                turn + 1, agentCtx.phase, toolName, error);
                        toolResults.add(LlmRequest.ContentBlock.toolResultError(block.getToolUseId(), error));
                        continue;
                    }

                    if ("finish".equals(block.getToolName())) {
                        finished = handleFinish(ctx, agentCtx, inputs, block, toolResults, turn);
                        finishProcessed = true;
                        // finish() already validated every write in this batch before reviewing it.
                        wroteVulnDemo = false;
                        wrotePoc = false;
                        ranValidation = false;
                        continue;
                    }

                    String result = executeToolCall(agentCtx, block);
                    toolResults.add(LlmRequest.ContentBlock.toolResult(block.getToolUseId(), result));
                    log.info("Agent tool result: turn={} phase={} tool={} ok={} result='{}'",
                            turn + 1, agentCtx.phase, toolName, !result.startsWith("Error:"),
                            singleLine(result, 300));
                    if (!result.startsWith("Error:")) {
                        ranValidation = ranValidation || "validate_artifacts".equals(toolName);
                        WriteScope scope = phaseEngine.inspectWriteScope(toolName, block.getToolInput());
                        wroteVulnDemo = wroteVulnDemo || scope.vulnDemo;
                        wrotePoc = wrotePoc || scope.poc;
                    }
                }

                messages.add(LlmRequest.Message.toolResults(toolResults));
                contextBuilder.appendTranscript(agentCtx, "tool_results", turn + 1, contextBuilder.buildToolResultEvent(toolResults));

                agentCtx.turns = turn + 1;

                if (!finished && (wroteVulnDemo || wrotePoc)) {
                    String focus = phaseEngine.determineAutoValidationFocus(phaseBeforeTurn, agentCtx, wroteVulnDemo, wrotePoc);
                    log.info("Agent auto-validation start: turn={} previousPhase={} focus={} wroteVulnDemo={} wrotePoc={}",
                            turn + 1, phaseBeforeTurn, focus, wroteVulnDemo, wrotePoc);
                    ValidationResult autoValidation = validationEngine.validateArtifacts(agentCtx, focus);
                    agentCtx.recordValidation(autoValidation);
                    agentCtx.phase = phaseEngine.nextPhaseAfterValidation(agentCtx, autoValidation, remaining - 1);
                    agentCtx.lastDirective = phaseEngine.buildPhaseDirective(agentCtx, autoValidation);
                    log.info("Agent auto-validation done: turn={} nextPhase={} result={}",
                            turn + 1, agentCtx.phase, autoValidation.summary());
                    String directive = phaseEngine.renderPhaseDirective(agentCtx.lastDirective);
                    messages.add(LlmRequest.Message.user(directive));
                    contextBuilder.appendTranscript(agentCtx, "directive", turn + 1, directive);
                } else if (!finished && ranValidation) {
                    agentCtx.phase = phaseEngine.nextPhaseAfterValidation(agentCtx, agentCtx.lastValidation, remaining - 1);
                    agentCtx.lastDirective = phaseEngine.buildPhaseDirective(agentCtx, agentCtx.lastValidation);
                    log.info("Agent manual validation directive: turn={} nextPhase={} result={}",
                            turn + 1, agentCtx.phase,
                            agentCtx.lastValidation == null ? "none" : agentCtx.lastValidation.summary());
                    String directive = phaseEngine.renderPhaseDirective(agentCtx.lastDirective);
                    messages.add(LlmRequest.Message.user(directive));
                    contextBuilder.appendTranscript(agentCtx, "directive", turn + 1, directive);
                }

                if (!finished) {
                    phaseEngine.updateProgressGuard(agentCtx);
                    if (agentCtx.abortReason != null) {
                        log.warn("Agent stopped by progress guard at turn {}: {}", turn + 1, agentCtx.abortReason);
                        ctx.reportProgress(agentCtx.abortReason);
                        break;
                    }
                }

                if (finished) break;
                contextBuilder.compactMessagesIfNeeded(messages, agentCtx, "after_turn_" + (turn + 1));
            }

            return completeAgentRun(ctx, agentCtx, session.memoryFile, inputs);
        } finally {
            agentCtx.cleanup();
        }
    }

    private Stage4Inputs prepareStageInputs(PipelineContext ctx) throws Exception {
        Object rawIntelligence = ctx.getCompletedStages().get(1).getData();
        rawIntelligence = com.jvuln.util.SourceSnapshots.alignIntelligence(rawIntelligence,
                ctx.getCompletedStages().get(2).getData());
        String intelligence = dataExtractor.trimIntelligence(rawIntelligence);
        String referenceAnalysis = dataExtractor.extractReferenceAnalysis(rawIntelligence);
        String pocExpFindings = dataExtractor.extractPocExpFindings(rawIntelligence);
        log.info("Stage 4 intelligence (first 500 chars): {}",
                intelligence.substring(0, Math.min(500, intelligence.length())));
        String patchDiff = dataExtractor.extractDiff(ctx, ctx.getCompletedStages().get(2).getData(), 4000);
        StageResult stage2 = ctx.getCompletedStages().get(2);
        String vulnerabilityFacts = dataExtractor.extractVulnerabilityFacts(
                stage2 == null ? null : stage2.getData());
        Object analysisData = ctx.getCompletedStages().get(3).getData();
        String triggerChain = dataExtractor.extractTriggerChain(analysisData);
        String rootCause = dataExtractor.extractRootCause(analysisData);
        String artifact = dataExtractor.extractArtifact(rawIntelligence);
        JavaProfile javaProfile = javaProfileResolver.resolveJavaProfile(ctx, rawIntelligence,
                referenceAnalysis);
        log.info("Selected Java profile: {} (Java {} / Spring Boot {})",
                javaProfile.getName(), javaProfile.getJavaVersion(), javaProfile.getSpringBootVersion());
        ctx.reportProgress("Using Java profile: " + javaProfile.getName());
        VerificationPlan plan = buildVerificationPlan(ctx, intelligence, referenceAnalysis,
                pocExpFindings, vulnerabilityFacts, triggerChain, rootCause, patchDiff, artifact);
        TraceTarget traceTarget = dataExtractor.extractTraceTarget(rawIntelligence, stage2.getData());
        if (traceTarget != null && traceTarget.isValid()) {
            log.info("Trace target: {}:{}:{} ({} packages, {} methods of interest)",
                    traceTarget.groupId, traceTarget.artifactId, traceTarget.version,
                    traceTarget.packages.size(), traceTarget.methodsOfInterest.size());
        } else {
            log.warn("Could not resolve trace target from intelligence/analysis data");
        }
        return new Stage4Inputs(intelligence, referenceAnalysis, pocExpFindings, patchDiff,
                vulnerabilityFacts, triggerChain, rootCause, artifact, javaProfile, plan, traceTarget);
    }

    private boolean handleFinish(PipelineContext ctx, AgentContext agentCtx, Stage4Inputs inputs,
                                 LlmRequest.ContentBlock block, List<LlmRequest.ContentBlock> toolResults,
                                 int turn) throws Exception {
        // Never review a prior attempt or a file batch that has not actually been executed.
        agentCtx.recordValidation(validationEngine.validateArtifacts(agentCtx, "full"));
        agentCtx.recordReview(reviewEngine.reviewGeneratedArtifacts(ctx, agentCtx, block.getToolInput(),
                inputs.intelligence, inputs.referenceAnalysis, inputs.pocExpFindings,
                inputs.vulnerabilityFacts, inputs.triggerChain, inputs.rootCause,
                inputs.patchDiff, inputs.artifact));
        VerificationReview review = agentCtx.verificationReview;
        boolean canRetry = review.requiresRevision() && agentCtx.reviewRevisions < MAX_REVIEW_REVISIONS
                && turn + REVIEW_CONTINUE_BUFFER < MAX_AGENT_TURNS;
        if (canRetry) {
            agentCtx.reviewRevisions++;
            agentCtx.phase = phaseEngine.nextPhaseAfterValidation(agentCtx, agentCtx.lastValidation,
                    MAX_AGENT_TURNS - turn - 1);
            agentCtx.lastDirective = phaseEngine.buildPhaseDirective(agentCtx, agentCtx.lastValidation);
            String feedback = reviewEngine.buildReviewerFeedback(review, agentCtx.reviewRevisions)
                    + "\n" + phaseEngine.renderPhaseDirective(agentCtx.lastDirective);
            toolResults.add(LlmRequest.ContentBlock.toolResultError(block.getToolUseId(), feedback));
            log.info("Agent finish rejected by reviewer: verdict={} revision={}/{} nextPhase={}",
                    review.verdict, agentCtx.reviewRevisions, MAX_REVIEW_REVISIONS, agentCtx.phase);
            return false;
        }
        agentCtx.summary = reviewEngine.mergeSummaryWithReview(block.getToolInput(), review);
        agentCtx.phase = AgentPhase.FINISHED;
        toolResults.add(LlmRequest.ContentBlock.toolResult(block.getToolUseId(),
                reviewEngine.buildFinishAcceptedMessage(review)));
        log.info("Agent finish finalized with reviewer verdict {}", review.verdict);
        return true;
    }

    private AgentSession initializeAgentSession(PipelineContext ctx, Stage4Inputs inputs,
                                                AgentContext agentCtx, Path cvePath,
                                                Path checkpointFile, Path memoryFile) throws Exception {
        skeletonWriter.writeMinimalSkeleton(cvePath.resolve("vuln-demo"), inputs.javaProfile);
        agentCtx.discoverExistingFiles();
        Map<String, String> vars = buildPromptVariables(ctx, inputs);
        String taskPrompt = promptRegistry.render(
                promptRegistry.getPrompt("current/artifact-agent-system"), vars);
        String baseUserPrompt = promptRegistry.render(
                promptRegistry.getPrompt("current/artifact-agent-user"), vars);
        AttemptMemory memory = memoryManager.loadAttemptMemory(memoryFile);
        agentCtx.attemptMemory = memory;
        memoryManager.restoreAgentContextFromMemory(agentCtx, memory);
        int resumedTurns = loadCheckpoint(ctx, agentCtx, checkpointFile);
        agentCtx.phase = phaseEngine.inferPhase(agentCtx);
        agentCtx.lastDirective = phaseEngine.buildPhaseDirective(agentCtx, agentCtx.lastValidation);
        String userPrompt = buildAttemptUserPrompt(ctx, agentCtx, baseUserPrompt, memory, resumedTurns);
        agentCtx.baseUserPrompt = userPrompt;
        agentCtx.transcriptFile = cvePath.resolve("stages/4_transcript.jsonl");
        agentCtx.contextSummaryFile = cvePath.resolve("stages/4_context_summary.md");
        agentCtx.baselineSnapshot = contextBuilder.captureWorkspaceSnapshot(agentCtx);
        agentCtx.previousSnapshot = new LinkedHashMap<>(agentCtx.baselineSnapshot);
        phaseEngine.initializeProgressGuard(agentCtx);
        contextBuilder.appendTranscript(agentCtx, "session_start", 0,
                contextBuilder.buildSessionStartEvent(agentCtx, resumedTurns));
        return new AgentSession(taskPrompt, userPrompt, memoryFile);
    }

    private Map<String, String> buildPromptVariables(PipelineContext ctx, Stage4Inputs inputs) {
        Map<String, String> vars = new HashMap<>();
        vars.put("cve_id", ctx.getCveId());
        vars.put("intelligence", inputs.intelligence);
        vars.put("reference_analysis", inputs.referenceAnalysis);
        vars.put("poc_exp_findings", inputs.pocExpFindings);
        vars.put("vulnerability_facts", inputs.vulnerabilityFacts);
        vars.put("trigger_chain", inputs.triggerChain);
        vars.put("root_cause", inputs.rootCause);
        vars.put("patch_diff", inputs.patchDiff);
        vars.put("artifact", inputs.artifact);
        vars.put("verification_plan", llmHelper.renderJson(inputs.verificationPlan.toMap()));
        JsonNode patch = mapper.valueToTree(ctx.getCompletedStages().get(2).getData());
        vars.put("source_snapshots", patch.path("sourceSnapshots").toString());
        vars.put("call_graphs", patch.path("callGraphs").toString());
        vars.put("java_version", inputs.javaProfile.getJavaVersion());
        vars.put("spring_boot_version", inputs.javaProfile.getSpringBootVersion());
        vars.put("syntax_constraints", inputs.javaProfile.getSyntaxConstraints() != null
                ? inputs.javaProfile.getSyntaxConstraints()
                : "Java " + inputs.javaProfile.getJavaVersion() + " syntax");
        return vars;
    }

    private int loadCheckpoint(PipelineContext ctx, AgentContext agentCtx, Path checkpointFile)
            throws Exception {
        int resumedTurns = 0;
        if (Files.exists(checkpointFile)) {
            try {
                JsonNode checkpoint = mapper.readTree(checkpointFile.toFile());
                resumedTurns = checkpoint.path("completedTurns").asInt(0);
                log.info("Found Stage 4 checkpoint from previous attempt at turn {}", resumedTurns);
                ctx.reportProgress("Loaded previous Stage 4 checkpoint from turn " + resumedTurns);
            } catch (Exception e) {
                log.warn("Could not read checkpoint, starting fresh: {}", e.getMessage());
            }
            Files.deleteIfExists(checkpointFile);
        }
        agentCtx.turns = 0;
        agentCtx.reviewRevisions = 0;
        return resumedTurns;
    }

    private String buildAttemptUserPrompt(PipelineContext ctx, AgentContext agentCtx,
                                         String baseUserPrompt, AttemptMemory memory,
                                         int resumedTurns) {
        StringBuilder prompt = new StringBuilder(baseUserPrompt);
        if ((resumedTurns > 0 || memory.hasRecords()) && !agentCtx.existingFiles.isEmpty()) {
            prompt.append("\n\n## RESUME CONTEXT\n");
            prompt.append("This is a fresh Stage 4 attempt.\n");
            if (resumedTurns > 0) {
                prompt.append("The previous attempt stopped after ").append(resumedTurns).append(" turns.\n");
            }
            prompt.append("The following files already exist — inspect them with read_file before rewriting:\n");
            for (String file : agentCtx.existingFiles) prompt.append("- ").append(file).append("\n");
            if (agentCtx.executionPlan != null) {
                prompt.append("\n## EXECUTION PLAN\n")
                        .append(llmHelper.renderJson(agentCtx.executionPlan.toMap())).append("\n");
            }
            if (memory.hasRecords()) {
                prompt.append("\n## ATTEMPT MEMORY\n").append(memoryManager.renderAttemptMemory(memory));
            }
            if (memory.sessionSummary != null && !memory.sessionSummary.trim().isEmpty()) {
                prompt.append("\n\n## COMPACTED SESSION SUMMARY\n")
                        .append(memory.sessionSummary.trim()).append("\n");
            }
            prompt.append("\nDo not continue the old control flow blindly. Re-plan from the current files and latest validator gap.");
        }
        String userHint = ctx.getUserHint();
        if (userHint != null && !userHint.trim().isEmpty()) {
            prompt.append("\n\n## USER HINT\n")
                    .append("A human operator provided the following guidance for this attempt. ")
                    .append("Treat it as high-priority direction:\n")
                    .append(userHint.trim()).append("\n");
        }
        return prompt.toString();
    }

    private List<LlmRequest.Message> initializeMessages(String userPrompt) {
        List<LlmRequest.Message> messages = new ArrayList<>();
        messages.add(LlmRequest.Message.user(userPrompt));
        return messages;
    }

    private StageResult completeAgentRun(PipelineContext ctx, AgentContext agentCtx,
                                         Path memoryFile, Stage4Inputs inputs) throws Exception {
        if (agentCtx.summary == null) {
            agentCtx.recordValidation(validationEngine.validateArtifacts(agentCtx, "full"));
            agentCtx.recordReview(reviewEngine.reviewGeneratedArtifacts(ctx, agentCtx, null,
                    inputs.intelligence, inputs.referenceAnalysis, inputs.pocExpFindings,
                    inputs.vulnerabilityFacts, inputs.triggerChain, inputs.rootCause,
                    inputs.patchDiff, inputs.artifact));
            agentCtx.summary = buildForcedSummary(agentCtx);
        }
        Map<String, Object> output = agentCtx.buildOutput();
        String failureReason = agentCtx.abortReason != null
                ? agentCtx.abortReason : phaseEngine.determineFailureReason(output);
        if (failureReason != null) output.put("failureReason", failureReason);
        memoryManager.persistAttemptMemory(memoryFile, agentCtx,
                failureReason == null ? "completed" : "failed",
                failureReason == null ? "" : failureReason);
        ctx.getWorkspaceManager().writeStageData(ctx.getCveId(), 4, output);
        if (failureReason == null && !ctx.isCancelled()) {
            if (ctx.getWorkspaceManager().releasePatchSourcesAfterVerifiedReproduction(ctx.getCveId(), output)) {
                ctx.reportProgress("Verified reproduction succeeded; before/after source snapshots deleted");
            }
        }
        ctx.reportProgress("Agent completed in " + agentCtx.turns + " turns");
        return failureReason == null ? StageResult.success(4, name(), output)
                : StageResult.failure(4, name(), failureReason);
    }

    private JsonNode buildForcedSummary(AgentContext agentCtx) {
        ObjectNode summary = mapper.createObjectNode();
        summary.put("vuln_demo_status",
                agentCtx.lastValidation != null && agentCtx.lastValidation.startupOk ? "startup_ok"
                        : (agentCtx.lastValidation != null && agentCtx.lastValidation.compileOk
                        ? "compile_ok" : "compile_failed"));
        summary.put("poc_status", agentCtx.verificationReview == null
                ? "unverified" : agentCtx.verificationReview.pocStatus);
        summary.put("verification_evidence", agentCtx.lastValidation == null
                ? "" : agentCtx.lastValidation.summary());
        summary.put("remaining_gap", agentCtx.verificationReview == null
                ? "Agent did not call finish." : agentCtx.verificationReview.reason);
        summary.put("notes", agentCtx.abortReason == null
                ? "Summary synthesized by backend validator because agent did not call finish."
                : agentCtx.abortReason);
        return reviewEngine.mergeSummaryWithReview(summary, agentCtx.verificationReview);
    }

    // ==================== Checkpoint ====================

    private void saveCheckpoint(Path cvePath, AgentContext ctx, String error) {
        try {
            Map<String, Object> ckpt = new LinkedHashMap<>();
            ckpt.put("completedTurns", ctx.turns);
            ckpt.put("error", error);
            ckpt.put("writtenFiles", new ArrayList<>(ctx.writtenFiles));
            ckpt.put("timestamp", System.currentTimeMillis());
            Path file = cvePath.resolve("stages/4_checkpoint.json");
            Files.createDirectories(file.getParent());
            mapper.writeValue(file.toFile(), ckpt);
            log.info("Saved checkpoint at turn {}", ctx.turns);
        } catch (Exception e) {
            log.error("Failed to save checkpoint: {}", e.getMessage());
        }
    }

    // ==================== LLM Call with Retry ====================


    // ==================== Tool Execution ====================

    private String executeToolCall(AgentContext ctx, LlmRequest.ContentBlock toolUse) {
        String toolName = toolUse.getToolName();
        JsonNode input = toolUse.getToolInput();
        log.info("Executing tool: {}", toolName);

        try {
            switch (toolName) {
                case "submit_plan": return doSubmitPlan(ctx, input);
                case "write_files": return toolExecutor.doWriteFiles(ctx, input);
                case "read_file":   return toolExecutor.doReadFile(ctx, input);
                case "read_log":    return toolExecutor.doReadLog(ctx, input);
                case "validate_artifacts": return doValidateArtifacts(ctx, input);
                case "inspect_runtime": return doInspectRuntime(ctx);
                default:            return "Unknown tool: " + toolName;
            }
        } catch (Exception e) {
            log.error("Tool {} failed: {}", toolName, e.getMessage());
            return "Error: " + e.getMessage();
        }
    }

    private String doSubmitPlan(AgentContext ctx, JsonNode input) {
        ExecutionPlan plan = ExecutionPlan.fromJson(input);
        if (!plan.isUsable()) {
            return "Error: submit_plan requires goal, firstBatchFiles, and validationSequence";
        }
        ctx.executionPlan = plan;
        ctx.phase = AgentPhase.GENERATE_MINIMAL;
        ctx.lastDirective = phaseEngine.buildPhaseDirective(ctx, ctx.lastValidation);
        return "Plan accepted. Phase switched to " + ctx.phase.name() + ".\n"
                + phaseEngine.renderPhaseDirective(ctx.lastDirective);
    }






    private String doValidateArtifacts(AgentContext ctx, JsonNode input) throws Exception {
        String focus = input.path("focus").asText("full").trim();
        ValidationResult result = validationEngine.validateArtifacts(ctx, focus.isEmpty() ? "full" : focus);
        ctx.recordValidation(result);
        return llmHelper.renderJson(result.toMap());
    }

    private String doInspectRuntime(AgentContext ctx) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("phase", ctx.phase.name());
        info.put("compileStatus", ctx.deriveCompileStatus());
        info.put("startupStatus", ctx.deriveStartupStatus());
        info.put("writtenFiles", new ArrayList<>(ctx.writtenFiles));
        if (ctx.lastValidation != null) {
            info.put("lastValidation", ctx.lastValidation.toMap());
        }
        if (ctx.lastDirective != null) {
            info.put("directive", ctx.lastDirective.toMap());
        }
        return llmHelper.renderJson(info);
    }

    // ==================== Utilities ====================

    private void copyField(JsonNode src, ObjectNode dst, String field) {
        JsonNode v = src.path(field);
        if (!v.isMissingNode()) dst.set(field, v);
    }






    private VerificationPlan buildVerificationPlan(PipelineContext ctx, String intelligence,
                                                   String referenceAnalysis, String pocExpFindings,
                                                   String vulnerabilityFacts,
                                                   String triggerChain,
                                                   String rootCause, String patchDiff, String artifact) {
        try {
            String taskPrompt = promptRegistry.getPrompt("current/artifact-verification-plan-system");
            String userTemplate = promptRegistry.getPrompt("current/artifact-verification-plan-user");
            Map<String, String> vars = new HashMap<>();
            vars.put("intelligence", intelligence);
            vars.put("reference_analysis", referenceAnalysis);
            vars.put("poc_exp_findings", pocExpFindings);
            vars.put("vulnerability_facts", vulnerabilityFacts);
            vars.put("trigger_chain", triggerChain);
            vars.put("root_cause", rootCause);
            vars.put("patch_diff", patchDiff);
            vars.put("artifact", artifact);
            String userPrompt = promptRegistry.render(userTemplate, vars);
            LlmResponse response = llmHelper.chatWithRetry(ctx,
                    LlmRequest.reasoning(LlmPromptStage.ARTIFACT_GENERATION, taskPrompt, userPrompt), 2);
            return VerificationPlan.fromJson(llmHelper.parseJsonObject(response.getContent()));
        } catch (Exception e) {
            log.warn("Verification plan generation failed, using fallback: {}", e.getMessage());
            return VerificationPlan.fallback(artifact, triggerChain, rootCause);
        }
    }

    private static final class Stage4Inputs {
        private final String intelligence;
        private final String referenceAnalysis;
        private final String pocExpFindings;
        private final String patchDiff;
        private final String vulnerabilityFacts;
        private final String triggerChain;
        private final String rootCause;
        private final String artifact;
        private final JavaProfile javaProfile;
        private final VerificationPlan verificationPlan;
        private final TraceTarget traceTarget;

        private Stage4Inputs(String intelligence, String referenceAnalysis, String pocExpFindings,
                             String patchDiff, String vulnerabilityFacts, String triggerChain,
                             String rootCause, String artifact, JavaProfile javaProfile,
                             VerificationPlan verificationPlan, TraceTarget traceTarget) {
            this.intelligence = intelligence;
            this.referenceAnalysis = referenceAnalysis;
            this.pocExpFindings = pocExpFindings;
            this.patchDiff = patchDiff;
            this.vulnerabilityFacts = vulnerabilityFacts;
            this.triggerChain = triggerChain;
            this.rootCause = rootCause;
            this.artifact = artifact;
            this.javaProfile = javaProfile;
            this.verificationPlan = verificationPlan;
            this.traceTarget = traceTarget;
        }
    }

    private static final class AgentSession {
        private final String taskPrompt;
        private final String userPrompt;
        private final Path memoryFile;

        private AgentSession(String taskPrompt, String userPrompt, Path memoryFile) {
            this.taskPrompt = taskPrompt;
            this.userPrompt = userPrompt;
            this.memoryFile = memoryFile;
        }
    }

}
