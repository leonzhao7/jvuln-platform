package com.jvuln.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.ArrayList;
import java.util.List;

/** Batches complete structured items using encoded prompt or selected text-field byte budgets. */
public final class JsonPromptBatches {
    private JsonPromptBatches() {}

    public static List<String> partition(ObjectNode context, String arrayField, List<? extends JsonNode> items,
                                         int maxBytes, int maxItems) {
        if (maxBytes < 1 || maxItems < 1) throw new IllegalArgumentException("Batch limits must be positive");
        List<String> prompts = new ArrayList<>();
        ObjectNode batch = context.deepCopy();
        ArrayNode entries = batch.putArray(arrayField);
        for (JsonNode item : items) {
            entries.add(item);
            if (entries.size() > maxItems || encodedBytes(batch) > maxBytes) {
                entries.remove(entries.size() - 1);
                if (entries.isEmpty()) throw new IllegalArgumentException("One prompt item exceeds the encoded byte budget");
                prompts.add(batch.toString());
                batch = context.deepCopy();
                entries = batch.putArray(arrayField);
                entries.add(item);
                if (encodedBytes(batch) > maxBytes) throw new IllegalArgumentException("One prompt item exceeds the encoded byte budget");
            }
        }
        if (!entries.isEmpty()) prompts.add(batch.toString());
        return prompts;
    }

    /** Counts raw UTF-8 text only; an oversized item stays whole in a batch of its own. */
    public static List<String> partitionByTextBytes(ObjectNode context, String arrayField,
                                                    List<? extends JsonNode> items, String textField, int maxBytes) {
        if (maxBytes < 1) throw new IllegalArgumentException("Batch limit must be positive");
        List<String> prompts = new ArrayList<>();
        ObjectNode batch = context.deepCopy();
        ArrayNode entries = batch.putArray(arrayField);
        long batchBytes = 0;
        for (JsonNode item : items) {
            int itemBytes = Utf8Text.bytes(item.path(textField).asText(""));
            if (!entries.isEmpty() && batchBytes + itemBytes > maxBytes) {
                prompts.add(batch.toString());
                batch = context.deepCopy();
                entries = batch.putArray(arrayField);
                batchBytes = 0;
            }
            entries.add(item);
            batchBytes += itemBytes;
        }
        if (!entries.isEmpty()) prompts.add(batch.toString());
        return prompts;
    }

    private static int encodedBytes(ObjectNode prompt) {
        return encodedBytes(prompt.toString());
    }

    public static int encodedBytes(String prompt) {
        return Utf8Text.bytes(TextNode.valueOf(prompt).toString());
    }
}
