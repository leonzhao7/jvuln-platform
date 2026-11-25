package com.jvuln.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/** A provider-neutral snapshot of caller-owned messages, including images and tool blocks. */
public final class LlmJsonCodec {
    private final ObjectMapper mapper;

    public LlmJsonCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode request(LlmCall call) {
        LlmRequest request = call.getRequest();
        ObjectNode result = mapper.createObjectNode();
        result.put("stage", request.getStage() == null ? null : request.getStage().name());
        result.put("taskPrompt", request.getTaskPrompt());
        result.put("globalPrompt", call.getPromptContext().getGlobalPrompt());
        result.put("stagePrompt", call.getPromptContext().getStagePrompt());
        result.put("jsonMode", request.isJsonMode());
        result.put("toolChoice", request.getToolChoice());
        ArrayNode messages = result.putArray("messages");
        if (request.getMessages() != null) {
            for (LlmRequest.Message message : request.getMessages()) messages.add(message(message));
        }
        ArrayNode tools = result.putArray("tools");
        if (request.getTools() != null) {
            for (LlmRequest.ToolDef tool : request.getTools()) {
                ObjectNode node = tools.addObject();
                node.put("name", tool.getName());
                node.put("description", tool.getDescription());
                node.set("inputSchema", mapper.valueToTree(tool.getInputSchema()));
            }
        }
        return result;
    }

    public ObjectNode response(LlmResponse response) {
        ObjectNode result = mapper.createObjectNode();
        result.put("content", response.getContent());
        result.put("promptTokens", response.getPromptTokens());
        result.put("completionTokens", response.getCompletionTokens());
        result.put("model", response.getModel());
        result.put("finishReason", response.getFinishReason());
        result.set("contentBlocks", blocks(response.getContentBlocks()));
        return result;
    }

    public ObjectNode message(LlmRequest.Message message) {
        ObjectNode result = mapper.createObjectNode();
        result.put("role", message.getRole());
        if (message.getContentBlocks() == null) {
            result.put("content", message.getTextContent());
        } else {
            result.set("content", blocks(message.getContentBlocks()));
        }
        return result;
    }

    private ArrayNode blocks(List<LlmRequest.ContentBlock> blocks) {
        ArrayNode result = mapper.createArrayNode();
        if (blocks == null) return result;
        for (LlmRequest.ContentBlock block : blocks) {
            ObjectNode node = result.addObject();
            node.put("type", block.getType());
            if ("text".equals(block.getType())) node.put("text", block.getText());
            if ("image".equals(block.getType())) {
                node.put("mediaType", block.getMediaType());
                node.put("base64Data", block.getBase64Data());
            }
            if ("tool_use".equals(block.getType())) {
                node.put("id", block.getToolUseId());
                node.put("name", block.getToolName());
                node.set("input", block.getToolInput() == null ? mapper.createObjectNode() : block.getToolInput().deepCopy());
            }
            if ("tool_result".equals(block.getType())) {
                node.put("toolUseId", block.getToolUseId());
                node.put("content", block.getToolResultContent());
                node.put("isError", block.isError());
            }
        }
        return result;
    }
}
