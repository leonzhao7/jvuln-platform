package com.jvuln.collector;

import com.jvuln.store.model.CveIntelligence;
import com.jvuln.store.model.SourceData;
import com.jvuln.store.model.SourceResult;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class IntelligenceAssemblerRepositoryTest {
    @Test void skipsGlobalGhsaHintsAndInfersTheActualRepositoryFromReferences() {
        String advisory = "https://github.com/advisories/GHSA-xphj-m9cc-8fmq";
        List<CveIntelligence.Article> references = Arrays.asList(
                new CveIntelligence.Article("", advisory, "GHSA", ""),
                new CveIntelligence.Article("", "https://github.com/apache/groovy/issues/1", "NVD", ""));
        SourceData data = new SourceData("", "", "", "", "org.codehaus.groovy", "groovy-all", "", "", "2.4.8", advisory,
                Collections.emptyList(), references, Collections.singletonList("2.4.8"));
        SourceResult source = new SourceResult(SourceResult.Source.GHSA, SourceResult.Status.SUCCESS, 0, "", "", "Groovy", data, "{}");
        IntelligenceAssembler.Draft draft = new IntelligenceAssembler().merge("CVE-2016-6814", Collections.singletonList(source));
        assertEquals("https://github.com/apache/groovy", draft.getSourceRepo());
    }
}
