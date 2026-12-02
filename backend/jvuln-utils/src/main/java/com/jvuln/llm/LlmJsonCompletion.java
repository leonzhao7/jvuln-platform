package com.jvuln.llm;

import java.util.ArrayList;
import java.util.List;

/** Output constraints and bounded recovery for JSON tasks without executable tools. */
public final class LlmJsonCompletion {

    private static final String INSTRUCTIONS =
            "This is a JSON completion task. Return exactly one JSON object matching the requested schema. "
            + "No tools are available for this request: do not call tools or request file/URL access. "
            + "Use the evidence embedded in the messages. Source paths and temporary directories are "
            + "evidence metadata, not locations you can access. State uncertainty when evidence is missing; "
            + "do not invent tool results or additional evidence.";

    private LlmJsonCompletion() {}

    public static String instructions(LlmRequest request) {
        return isCompletion(request) ? INSTRUCTIONS : null;
    }

    public static boolean needsRecovery(LlmRequest request, LlmResponse response) {
        return isCompletion(request) && (response.hasToolUse()
                || "tool_calls".equals(response.getFinishReason())
                || "tool_use".equals(response.getFinishReason()));
    }

    public static LlmRequest recoveryRequest(LlmRequest request, LlmResponse response) {
        List<LlmRequest.Message> messages = new ArrayList<>(request.getMessages());
        if (!response.getContentBlocks().isEmpty()) {
            messages.add(LlmRequest.Message.assistantWithBlocks(response.getContentBlocks()));
            List<LlmRequest.ContentBlock> results = new ArrayList<>();
            for (LlmRequest.ContentBlock tool : response.getToolUses()) {
                results.add(LlmRequest.ContentBlock.toolResultError(tool.getToolUseId(),
                        "Tool unavailable. No action was executed. Use the supplied evidence."));
            }
            if (!results.isEmpty()) messages.add(LlmRequest.Message.toolResults(results));
        }
        messages.add(LlmRequest.Message.user("Your previous response requested tools instead of "
                + "completing the JSON analysis. " + INSTRUCTIONS + " Complete the analysis now."));
        return new LlmRequest(request.getStage(), request.getTaskPrompt(), messages, true);
    }

    private static boolean isCompletion(LlmRequest request) {
        return request.isJsonMode() && !request.hasTools();
    }
}
