package com.jvuln.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.model.PocExpFinding;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TavilyPocSearcherTest {

    @Test
    void parsesUniqueHttpSearchResultsAsPocFindings() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        TavilyPocSearcher searcher = new TavilyPocSearcher("", mapper);
        JsonNode response = mapper.readTree("{\"results\":["
                + "{\"title\":\"Exploit\",\"url\":\"https://github.com/acme/cve-poc\","
                + "\"content\":\"CVE reproduction\"},"
                + "{\"title\":\"Duplicate\",\"url\":\"https://github.com/acme/cve-poc\","
                + "\"content\":\"duplicate\"},"
                + "{\"title\":\"Invalid\",\"url\":\"javascript:alert(1)\","
                + "\"content\":\"ignored\"}]} ");

        List<PocExpFinding> findings = searcher.parseResults(response);

        assertEquals(1, findings.size());
        assertEquals("Exploit", findings.get(0).getTitle());
        assertEquals("CVE reproduction", findings.get(0).getSearchExcerpt());
        assertEquals("DISCOVERED", findings.get(0).getStatus());
        assertTrue(findings.get(0).getUrl().startsWith("https://"));
    }
}
