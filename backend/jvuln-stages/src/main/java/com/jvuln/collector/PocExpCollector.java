package com.jvuln.collector;

import com.jvuln.store.model.PocExpFinding;
import com.jvuln.store.model.PocExpSearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.jvuln.util.ValueUtils.errorMessage;
import static com.jvuln.util.ValueUtils.limit;

@Component
class PocExpCollector {

    private static final Logger log = LoggerFactory.getLogger(PocExpCollector.class);
    private static final int MAX_EMBEDDED_CONTENT = 12000;
    private static final int MAX_EMBEDDED_MANIFEST = 8000;

    private final TavilyPocSearcher searcher;
    private final GitHubProjectDownloader githubDownloader;
    private final MineruUrlExtractor mineruExtractor;

    PocExpCollector(TavilyPocSearcher searcher, GitHubProjectDownloader githubDownloader,
                    MineruUrlExtractor mineruExtractor) {
        this.searcher = searcher;
        this.githubDownloader = githubDownloader;
        this.mineruExtractor = mineruExtractor;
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
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("PoC/EXP search cancelled", e);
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
        try {
            if (githubDownloader.repositoryInfo(finding.getUrl()) != null) {
                GitHubProjectDownloader.DownloadResult downloaded = githubDownloader.download(
                        finding.getUrl(), cveRoot, finding.getTitle());
                progress.accept("Downloaded GitHub PoC project: " + finding.getTitle()
                        + " (" + downloaded.fileCount + " files)");
                return finding.withRepository("DOWNLOADED", downloaded.repositoryPath,
                        downloaded.manifestPath, preview(downloaded.manifest, MAX_EMBEDDED_MANIFEST), "");
            }
            if (!mineruExtractor.isConfigured()) {
                progress.accept("MinerU URL extraction skipped for " + finding.getUrl()
                        + ": configure credentials in Settings or MINERU_API_TOKEN");
                return finding.withMaterial("MINERU_NOT_CONFIGURED", "", "", "",
                        "MinerU API token is not configured");
            }
            MineruUrlExtractor.ExtractionResult extracted = mineruExtractor.extract(
                    finding.getUrl(), finding.getTitle(), cveRoot);
            progress.accept("Extracted PoC/EXP page with MinerU: " + finding.getTitle());
            return finding.withExtraction("EXTRACTED", extracted.contentPath,
                    preview(extracted.markdown, MAX_EMBEDDED_CONTENT), "");
        } catch (Exception e) {
            String message = limit(errorMessage(e, 500), 500);
            log.warn("Could not retrieve PoC/EXP material from {}: {}", finding.getUrl(), message);
            progress.accept("PoC/EXP reference retrieval failed for " + finding.getUrl()
                    + ": " + limit(message, 200));
            return finding.withMaterial("FAILED", "", "", "", message);
        }
    }

    private String preview(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) return value == null ? "" : value;
        return value.substring(0, maxLength) + "\n...[truncated; read the referenced local file for complete content]";
    }
}
