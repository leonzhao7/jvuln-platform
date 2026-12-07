package com.jvuln.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonPromptBatchesTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void measuresEscapedWireBytesAndKeepsEveryItemInOrder() throws Exception {
        ObjectNode context = mapper.createObjectNode().put("cve", "CVE-2016-6814");
        List<ObjectNode> items = new ArrayList<>();
        for (int i = 0; i < 20; i++) items.add(mapper.createObjectNode().put("id", i).put("text", "\\\"\n漏洞🧪"));
        List<String> batches = JsonPromptBatches.partition(context, "files", items, 512, 3);
        int next = 0;
        for (String batch : batches) {
            assertTrue(mapper.writeValueAsBytes(batch).length <= 512);
            assertTrue(mapper.readTree(batch).path("files").size() <= 3);
            for (com.fasterxml.jackson.databind.JsonNode item : mapper.readTree(batch).path("files")) assertEquals(next++, item.path("id").asInt());
        }
        assertEquals(20, next);
        assertFalse(context.has("files"));
    }

    @Test void rejectsAnOversizedItemInsteadOfSendingItOrDroppingItsTail() {
        ObjectNode item = mapper.createObjectNode().put("diff", String.join("", Collections.nCopies(100, "\\\"\n")));
        assertThrows(IllegalArgumentException.class, () -> JsonPromptBatches.partition(mapper.createObjectNode(), "files",
                Collections.singletonList(item), 128, 24));
    }

    @Test void textBudgetDoesNotSplitSmallFilesByCountOrJsonOverhead() throws Exception {
        ObjectNode context = mapper.createObjectNode().put("description", String.join("", Collections.nCopies(1000, "metadata")));
        List<ObjectNode> files = new ArrayList<>();
        for (int i = 0; i < 100; i++) files.add(mapper.createObjectNode().put("file", i).put("diff", "\"\n"));
        List<String> batches = JsonPromptBatches.partitionByTextBytes(context, "files", files, "diff", 200);
        assertEquals(1, batches.size());
        assertEquals(100, mapper.readTree(batches.get(0)).path("files").size());
        assertTrue(JsonPromptBatches.encodedBytes(batches.get(0)) > 200);
        assertFalse(context.has("files"));
    }

    @Test void textBudgetCountsUtf8BytesAndStartsTheNextWholeFileOnlyAboveTheLimit() throws Exception {
        List<ObjectNode> files = Arrays.asList(mapper.createObjectNode().put("diff", "漏洞").put("file", "A"),
                mapper.createObjectNode().put("diff", "漏洞").put("file", "B"),
                mapper.createObjectNode().put("diff", "+").put("file", "C"));
        List<String> batches = JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(), "files", files, "diff", 12);
        assertEquals(2, batches.size());
        int next = 0;
        for (String prompt : batches) {
            int diffBytes = 0;
            for (JsonNode file : mapper.readTree(prompt).path("files")) {
                assertEquals(files.get(next++), file);
                diffBytes += Utf8Text.bytes(file.path("diff").asText());
            }
            assertTrue(diffBytes <= 12);
        }
        assertEquals(3, next);
        assertEquals(2, mapper.readTree(batches.get(0)).path("files").size());
    }

    @Test void oversizedWholeItemsGetTheirOwnBatchInOrder() throws Exception {
        ObjectNode huge = mapper.createObjectNode().put("file", "huge").put("diff", "abcdefghij");
        List<ObjectNode> files = Arrays.asList(mapper.createObjectNode().put("diff", "abc"), huge,
                mapper.createObjectNode().put("diff", ""), mapper.createObjectNode().put("diff", "xy"));
        List<String> batches = JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(), "files", files, "diff", 5);
        assertEquals(3, batches.size());
        assertEquals(1, mapper.readTree(batches.get(1)).path("files").size());
        assertEquals(huge, mapper.readTree(batches.get(1)).path("files").path(0));
        assertEquals("abcdefghij", mapper.readTree(batches.get(1)).path("files").path(0).path("diff").asText());
        int next = 0;
        for (String batch : batches) for (JsonNode file : mapper.readTree(batch).path("files")) assertEquals(files.get(next++), file);
        assertEquals(files.size(), next);
    }

    @Test void consecutiveOversizedItemsEachGetTheirOwnBatch() throws Exception {
        List<ObjectNode> files = Arrays.asList(mapper.createObjectNode().put("diff", "first"),
                mapper.createObjectNode().put("diff", "second"));
        List<String> batches = JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(), "files", files, "diff", 1);
        assertEquals(2, batches.size());
        for (int i = 0; i < batches.size(); i++) {
            JsonNode entries = mapper.readTree(batches.get(i)).path("files");
            assertEquals(1, entries.size());
            assertEquals(files.get(i), entries.path(0));
        }
    }

    @Test void aSingleOversizedItemIsSentAndEmptyInputMakesNoBatch() throws Exception {
        ObjectNode file = mapper.createObjectNode().put("diff", "oversized");
        List<String> batches = JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(), "files",
                Collections.singletonList(file), "diff", 1);
        assertEquals(1, batches.size());
        assertEquals(file, mapper.readTree(batches.get(0)).path("files").path(0));
        assertTrue(JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(), "files", Collections.emptyList(), "diff", 1).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> JsonPromptBatches.partitionByTextBytes(mapper.createObjectNode(),
                "files", Collections.singletonList(file), "diff", 0));
    }
}
