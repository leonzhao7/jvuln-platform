package com.jvuln.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SourceRepositoryUrlsTest {
    @Test void globalGhsaPagesCannotBecomeSourceRepositories() {
        assertEquals("", SourceRepositoryUrls.repository("https://github.com/advisories/GHSA-xphj-m9cc-8fmq"));
        assertEquals("", SourceRepositoryUrls.repository("https://github.com/topics/groovy"));
        assertEquals("https://github.com/apache/groovy", SourceRepositoryUrls.repository("https://github.com/apache/groovy/commit/abcd"));
        assertEquals("https://github.com/apache/groovy", SourceRepositoryUrls.repository("https://github.com/apache/groovy/security/advisories/GHSA-test"));
    }

    @Test void readsGroovyScmMetadataWithoutTreatingTheHomepageAsARepository() throws Exception {
        assertEquals("https://github.com/apache/groovy", SourceRepositoryUrls.fromPom(
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><url>http://groovy-lang.org</url><scm>"
                + "<connection>scm:git:https://github.com/apache/groovy.git</connection></scm></project>"));
        assertEquals("", SourceRepositoryUrls.fromPom("<project><url>https://github.com/advisories/GHSA-test</url></project>"));
        assertEquals("https://github.com/apache/groovy", SourceRepositoryUrls.repository("git@github.com:apache/groovy.git"));
    }
}
