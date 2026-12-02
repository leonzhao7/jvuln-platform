package com.jvuln.collector;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jvuln.store.model.PocExpFinding;
import com.jvuln.store.model.PocExpSearchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PocExpCollectorTest {

    @TempDir
    Path tempDir;

    @Test
    void downloadsGithubProjectsAndExtractsOtherUrlsWithMineru() {
        List<PocExpFinding> searchResults = Arrays.asList(
                finding("Project", "https://github.com/acme/cve-poc"),
                finding("Article", "https://security.example.org/cve-poc"));
        TavilyPocSearcher searcher = new TavilyPocSearcher("", new ObjectMapper()) {
            @Override
            boolean isConfigured() { return true; }

            @Override
            PocExpSearchResult search(String cveId, java.util.function.Consumer<String> progress) {
                return PocExpSearchResult.completed(searchResults, 1);
            }
        };
        GitHubProjectDownloader downloader = new GitHubProjectDownloader(
                new ObjectMapper(), "", 1024 * 1024) {
            @Override
            DownloadResult download(String url, Path cveRoot, String title) {
                return new DownloadResult("references/poc-repositories/acme__cve-poc",
                        "references/poc-repositories/acme__cve-poc/PROJECT-MANIFEST.txt",
                        3, "README.md\npoc/exploit.sh\n");
            }
        };
        MineruUrlExtractor mineru = new MineruUrlExtractor("", new ObjectMapper()) {
            @Override
            boolean isConfigured() { return true; }

            @Override
            ExtractionResult extract(String url, String title, Path cveRoot) {
                return new ExtractionResult("# Extracted PoC", "references/poc-exp/page.md");
            }
        };
        List<String> progress = new ArrayList<>();
        EvidencePageFetcher fallback = mock(EvidencePageFetcher.class);

        PocExpSearchResult result = new PocExpCollector(searcher, downloader, mineru, fallback)
                .collect("CVE-2026-1000", tempDir, progress::add);
        List<PocExpFinding> findings = result.getFindings();

        assertEquals(2, findings.size());
        assertEquals("DOWNLOADED", findings.get(0).getStatus());
        assertEquals("references/poc-repositories/acme__cve-poc",
                findings.get(0).getRepositoryPath());
        assertEquals("EXTRACTED", findings.get(1).getStatus());
        assertEquals("references/poc-exp/page.md", findings.get(1).getContentPath());
        assertEquals(3, progress.size());
        assertEquals("COMPLETED", result.getSearchStatus().getStatus());
        assertEquals(1, result.getSearchStatus().getAttempts());
        verifyNoInteractions(fallback);
    }

    @Test
    void knownAdvisoriesRemainSearchRecordsWithoutArchiving() {
        String cveId = "CVE-2026-1000";
        List<PocExpFinding> advisories = Arrays.asList(
                finding("GitHub advisory", "https://github.com/advisories/GHSA-abcd-1234-5678"),
                finding("Vendor security notices", "https://tomcat.apache.org/security-9.html#example"));
        TavilyPocSearcher searcher = mock(TavilyPocSearcher.class);
        when(searcher.isConfigured()).thenReturn(true);
        when(searcher.search(eq(cveId), any())).thenReturn(PocExpSearchResult.completed(advisories, 1));
        GitHubProjectDownloader downloader = mock(GitHubProjectDownloader.class);
        MineruUrlExtractor mineru = mock(MineruUrlExtractor.class);
        EvidencePageFetcher fallback = mock(EvidencePageFetcher.class);

        PocExpSearchResult result = new PocExpCollector(searcher, downloader, mineru, fallback)
                .collect(cveId, tempDir, message -> { });

        assertEquals("COMPLETED", result.getSearchStatus().getStatus());
        assertEquals(advisories.size(), result.getFindings().size());
        for (int i = 0; i < advisories.size(); i++) {
            PocExpFinding finding = result.getFindings().get(i);
            assertEquals(advisories.get(i).getUrl(), finding.getUrl());
            assertEquals(advisories.get(i).getSearchExcerpt(), finding.getSearchExcerpt());
            assertEquals("ADVISORY_NOT_ARCHIVED", finding.getStatus());
            assertEquals("", finding.getContentPath());
            assertEquals("", finding.getRepositoryPath());
        }
        verifyNoInteractions(downloader, mineru, fallback);
    }

    @Test
    void keepsFailedSearchesAvailableWithoutTryingToDownloadReferences() {
        TavilyPocSearcher searcher = new TavilyPocSearcher("test-key", new ObjectMapper()) {
            @Override
            PocExpSearchResult search(String cveId, java.util.function.Consumer<String> progress) {
                return PocExpSearchResult.failed(4, "ReadTimeoutException");
            }
        };
        List<String> progress = new ArrayList<>();

        PocExpSearchResult result = new PocExpCollector(searcher, null, null, null)
                .collect("CVE-2021-21350", tempDir, progress::add);

        assertEquals("FAILED", result.getSearchStatus().getStatus());
        assertEquals("ReadTimeoutException", result.getSearchStatus().getErrorMessage());
        assertEquals(4, result.getSearchStatus().getAttempts());
        assertEquals(0, result.getFindings().size());
        assertEquals("Tavily PoC/EXP search failed: ReadTimeoutException", progress.get(0));
    }

    private PocExpFinding finding(String title, String url) {
        return new PocExpFinding(title, url, "TAVILY_POC", "search excerpt",
                "search excerpt", "DISCOVERED", "", "", "", "");
    }
}
