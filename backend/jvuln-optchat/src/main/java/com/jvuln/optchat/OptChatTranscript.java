package com.jvuln.optchat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jvuln.util.ContentHash;

import java.util.ArrayList;
import java.util.List;

/** Logs new messages once when an agent sends a growing history; every raw exchange is still archived. */
final class OptChatTranscript {
    private final ObjectMapper mapper;
    private String lastTask;
    private List<String> previous = new ArrayList<>();

    OptChatTranscript(ObjectMapper mapper, JsonNode lastExchange) {
        this.mapper = mapper;
        if (lastExchange != null) committed(lastExchange.path("request"), lastExchange.path("response"));
    }

    ArrayNode prepare(JsonNode request, JsonNode response, String status, String error) {
        List<String> current = fingerprints(request.path("messages"));
        int shared = 0;
        boolean sameTask = taskKey(request).equals(lastTask);
        if (sameTask) {
            while (shared < Math.min(current.size(), previous.size())
                    && current.get(shared).equals(previous.get(shared))) shared++;
        }
        ArrayNode result = mapper.createArrayNode();
        String task = request.path("taskPrompt").asText("");
        if ((!sameTask || shared == 0) && !task.trim().isEmpty()) {
            add(result, "note", "[stage " + request.path("stage").asText("diagnostic") + "] " + task);
        }
        JsonNode messages = request.path("messages");
        for (int i = shared; i < messages.size(); i++) {
            JsonNode message = messages.get(i);
            content(result, message.path("role").asText(), message.path("content"),
                    "/request/messages/" + i + "/content");
        }
        if (response != null && !response.isNull()) {
            JsonNode blocks = response.path("contentBlocks");
            if (blocks.size() > 0) content(result, "assistant", blocks, "/response/contentBlocks");
            else content(result, "assistant", response.path("content"), "/response/content");
        }
        if (!"complete".equals(status)) {
            add(result, "echo", "LLM exchange " + status + ": " + error);
        }
        return result;
    }

    void committed(JsonNode request, JsonNode response) {
        lastTask = taskKey(request);
        previous = fingerprints(request.path("messages"));
        if (response != null && !response.isNull()) {
            ObjectNode assistant = mapper.createObjectNode().put("role", "assistant");
            JsonNode blocks = response.path("contentBlocks");
            assistant.set("content", blocks.size() > 0 ? blocks : response.path("content"));
            previous.add(fingerprint(assistant));
        }
    }

    private String taskKey(JsonNode request) {
        return ContentHash.sha256(request.path("stage").asText() + "\n" + request.path("taskPrompt").asText());
    }

    private List<String> fingerprints(JsonNode messages) {
        List<String> result = new ArrayList<>();
        for (JsonNode message : messages) result.add(fingerprint(message));
        return result;
    }

    private String fingerprint(JsonNode message) {
        JsonNode content = message.path("content");
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            boolean onlyText = true;
            for (JsonNode block : content) {
                if (!"text".equals(block.path("type").asText())) onlyText = false;
                else text.append(block.path("text").asText());
            }
            if (onlyText) return ContentHash.sha256(message.path("role").asText() + "\ntext:" + text);
        }
        return ContentHash.sha256(message.path("role").asText() + "\n"
                + (content.isTextual() ? "text:" + content.asText() : content.toString()));
    }

    private void content(ArrayNode result, String role, JsonNode content, String pointer) {
        String kind = "assistant".equals(role) ? "talk" : "user";
        if (content.isTextual()) {
            add(result, kind, content.asText());
            return;
        }
        if (!content.isArray()) return;
        for (int i = 0; i < content.size(); i++) {
            JsonNode block = content.get(i);
            String type = block.path("type").asText();
            if ("text".equals(type)) add(result, kind, block.path("text").asText());
            if ("tool_use".equals(type)) {
                add(result, "tool", block.path("name").asText() + "#" + block.path("id").asText()
                        + " " + block.path("input"));
            }
            if ("tool_result".equals(type)) {
                add(result, "echo", block.path("toolUseId").asText()
                        + (block.path("isError").asBoolean() ? " ERROR: " : ": ") + block.path("content").asText());
            }
            if ("image".equals(type)) {
                String name = ContentHash.sha256(block.path("base64Data").asText()).substring(0, 16);
                ObjectNode entry = add(result, kind, "[image " + name + "]");
                entry.put("imagePointer", pointer + "/" + i);
            }
        }
    }

    private ObjectNode add(ArrayNode result, String kind, String text) {
        ObjectNode node = result.addObject();
        node.put("kind", kind);
        node.put("text", text);
        return node;
    }
}
