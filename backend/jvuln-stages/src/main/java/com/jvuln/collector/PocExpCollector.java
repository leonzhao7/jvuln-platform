package com.jvuln.collector;

import com.jvuln.store.model.EvidenceResult;
import com.jvuln.store.model.PocExpFinding;
import com.jvuln.store.model.PocExpSearchResult;
import com.jvuln.util.ReferenceFiles;
import com.jvuln.util.SecurityAdvisoryUrls;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.jvuln.util.ValueUtils.errorMessage;
import static com.jvuln.util.ValueUtils.limit;
import static com.jvuln.util.ValueUtils.rethrowIfInterrupted;

@Component
class PocExpCollector {

    private static final Logger log = LoggerFactory.getLogger(PocExpCollector.class);
    private static final int MAX_EMBEDDED_CONTENT = 12000;
    private static final int MAX_EMBEDDED_MANIFEST = 8000;

    private final TavilyPocSearcher searcher;
    private final GitHubProjectDownloader githubDownloader;
    private final MineruUrlExtractor mineruExtractor;
    private final EvidencePageFetcher pageFetcher;

    PocExpCollector(TavilyPocSearcher searcher, GitHubProjectDownloader githubDownloader,
                    MineruUrlExtractor mineruExtractor, EvidencePageFetcher pageFetcher) {
        this.searcher = searcher;
        this.githubDownloader = githubDownloader;
        this.mineruExtractor = mineruExtractor;
        this.pageFetcher = pageFetcher;
    }

    PocExpSearchResult collect(String cveId, Path cveRoot, Consumer<String> progress) {
        if (!searcher.isConfigured()) {
            progress.accept("Tavily PoC/EXP search skipped: configure credentials in Settings or TAVILY_API_KEY");
            return PocExpSearchResult.notConfigured();
        }
        PocExpSearchResult search;
        try {
            search = searcher.search(cveId, progress);
        } catch (Exception e) {
            rethrowIfInterrupted(e, "PoC/EXP search cancelled");
            log.warn("Tavily PoC/EXP search failed for {}: {}", cveId, errorMessage(e, 300));
            progress.accept("Tavily PoC/EXP search failed: " + errorMessage(e, 200));
            return PocExpSearchResult.failed(0, errorMessage(e, 500));
        }
        if ("FAILED".equals(search.getSearchStatus().getStatus())) {
            String message = search.getSearchStatus().getErrorMessage();
            log.warn("Tavily PoC/EXP search failed for {} after {} attempt(s): {}",
                    cveId, search.getSearchStatus().getAttempts(), limit(message, 300));
            progress.accept("Tavily PoC/EXP search failed: " + limit(message, 200));
            return search;
        }
        List<PocExpFinding> results = search.getFindings();
        if (results.isEmpty()) {
            progress.accept("Tavily did not find public PoC/EXP references for " + cveId);
            return search;
        }

        progress.accept("Tavily found " + results.size() + " PoC/EXP candidate URL(s)");
        List<PocExpFinding> enriched = new ArrayList<>();
        for (PocExpFinding finding : results) {
            enriched.add(enrich(finding, cveRoot, progress));
        }
        return search.withFindings(enriched);
    }

    private PocExpFinding enrich(PocExpFinding finding, Path cveRoot, Consumer<String> progress) {
        if (SecurityAdvisoryUrls.isKnownAdvisory(finding.getUrl())) {
            progress.accept("Skipped Tavily archive for security advisory: " + finding.getUrl());
            return finding.withMaterial("ADVISORY_NOT_ARCHIVED", "", "", "", "");
        }
        try {
            if (githubDownloader.repositoryInfo(finding.getUrl()) != null) {
                GitHubProjectDownloader.DownloadResult downloaded = githubDownloader.download(
                        finding.getUrl(), cveRoot, finding.getTitle());
                progress.accept("Downloaded GitHub PoC project: " + finding.getTitle()
                        + " (" + downloaded.fileCount + " files)");
                return finding.withRepository("DOWNLOADED", downloaded.repositoryPath,
                        downloaded.manifestPath, preview(downloaded.manifest, MAX_EMBEDDED_MANIFEST), "");
            }
            return extractPage(finding, cveRoot, progress);
        } catch (Exception e) {
            rethrowIfInterrupted(e, "PoC/EXP reference retrieval cancelled");
            String message = limit(errorMessage(e, 500), 500);
            log.warn("Could not retrieve PoC/EXP material from {}: {}", finding.getUrl(), message);
            progress.accept("PoC/EXP reference retrieval failed for " + finding.getUrl()
                    + ": " + limit(message, 200));
            return finding.withMaterial("FAILED", "", "", "", message);
        }
    }

    private PocExpFinding extractPage(PocExpFinding finding, Path cveRoot,
                                      Consumer<String> progress) throws Exception {
        String extractionError;
        try {
            if (!mineruExtractor.isConfigured()) {
                throw new IllegalStateException("MinerU API token is not configured");
            }
            MineruUrlExtractor.ExtractionResult extracted = mineruExtractor.extract(
                    finding.getUrl(), finding.getTitle(), cveRoot);
            progress.accept("Extracted PoC/EXP page with MinerU: " + finding.getTitle());
            return finding.withExtraction("EXTRACTED", extracted.contentPath,
                    preview(extracted.markdown, MAX_EMBEDDED_CONTENT), "");
        } catch (Exception e) {
            rethrowIfInterrupted(e, "PoC/EXP reference retrieval cancelled");
            extractionError = errorMessage(e, 500);
            log.warn("MinerU could not extract {}; downloading the full page: {}",
                    finding.getUrl(), extractionError);
            progress.accept("MinerU unavailable for " + finding.getUrl() + ": "
                    + limit(extractionError, 200) + "; downloading the full page directly");
        }

        EvidencePageFetcher.FetchOutcome fetched = pageFetcher.fetchFullPage(finding.getUrl());
        rethrowIfInterrupted(null, "PoC/EXP reference retrieval cancelled");
        if (fetched.getStatus() != EvidenceResult.FetchStatus.SUCCESS) {
            throw new IOException(limit(extractionError, 200) + "; full-page download failed: "
                    + limit(fetched.getErrorMessage(), 200));
        }
        String contentPath = ReferenceFiles.writeFullPage(cveRoot, finding.getUrl(), finding.getTitle(),
                fetched.getExcerpt(), fetched.getSource(), fetched.getContentType());
        progress.accept("Downloaded full PoC/EXP page: " + finding.getTitle());
        return finding.withExtraction("FETCHED", contentPath,
                preview(fetched.getExcerpt(), MAX_EMBEDDED_CONTENT), "");
    }

    private String preview(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) return value == null ? "" : value;
        return value.substring(0, maxLength) + "\n...[truncated; read the referenced local file for complete content]";
    }
}
