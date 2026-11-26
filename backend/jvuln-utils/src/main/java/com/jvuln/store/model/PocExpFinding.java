package com.jvuln.store.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import static com.jvuln.util.ValueUtils.text;

/** A public PoC/EXP reference discovered for a CVE and its locally saved material. */
public class PocExpFinding {

    private final String title;
    private final String url;
    private final String source;
    private final String summary;
    private final String searchExcerpt;
    private final String status;
    private final String contentPath;
    private final String repositoryPath;
    private final String manifestPath;
    private final String errorMessage;
    private final String extractedContent;
    private final String repositoryManifest;

    @JsonCreator
    public PocExpFinding(@JsonProperty("title") String title,
                         @JsonProperty("url") String url,
                         @JsonProperty("source") String source,
                         @JsonProperty("summary") String summary,
                         @JsonProperty("searchExcerpt") String searchExcerpt,
                         @JsonProperty("status") String status,
                         @JsonProperty("contentPath") String contentPath,
                         @JsonProperty("repositoryPath") String repositoryPath,
                         @JsonProperty("manifestPath") String manifestPath,
                         @JsonProperty("errorMessage") String errorMessage,
                         @JsonProperty("extractedContent") String extractedContent,
                         @JsonProperty("repositoryManifest") String repositoryManifest) {
        this.title = text(title);
        this.url = text(url);
        this.source = text(source);
        this.summary = text(summary);
        this.searchExcerpt = text(searchExcerpt);
        this.status = text(status);
        this.contentPath = text(contentPath);
        this.repositoryPath = text(repositoryPath);
        this.manifestPath = text(manifestPath);
        this.errorMessage = text(errorMessage);
        this.extractedContent = text(extractedContent);
        this.repositoryManifest = text(repositoryManifest);
    }

    public PocExpFinding(String title, String url, String source, String summary,
                         String searchExcerpt, String status, String contentPath,
                         String repositoryPath, String manifestPath, String errorMessage) {
        this(title, url, source, summary, searchExcerpt, status, contentPath,
                repositoryPath, manifestPath, errorMessage, "", "");
    }

    public PocExpFinding withMaterial(String resultStatus, String savedContentPath,
                                      String savedRepositoryPath, String savedManifestPath,
                                      String error) {
        return new PocExpFinding(title, url, source, summary, searchExcerpt, resultStatus,
                savedContentPath, savedRepositoryPath, savedManifestPath, error,
                extractedContent, repositoryManifest);
    }

    public PocExpFinding withExtraction(String resultStatus, String savedContentPath,
                                       String content, String error) {
        return new PocExpFinding(title, url, source, summary, searchExcerpt, resultStatus,
                savedContentPath, repositoryPath, manifestPath, error, content, repositoryManifest);
    }

    public PocExpFinding withRepository(String resultStatus, String savedRepositoryPath,
                                        String savedManifestPath, String manifest, String error) {
        return new PocExpFinding(title, url, source, summary, searchExcerpt, resultStatus,
                contentPath, savedRepositoryPath, savedManifestPath, error,
                extractedContent, manifest);
    }

    public String getTitle() { return title; }
    public String getUrl() { return url; }
    public String getSource() { return source; }
    public String getSummary() { return summary; }
    public String getSearchExcerpt() { return searchExcerpt; }
    public String getStatus() { return status; }
    public String getContentPath() { return contentPath; }
    public String getRepositoryPath() { return repositoryPath; }
    public String getManifestPath() { return manifestPath; }
    public String getErrorMessage() { return errorMessage; }
    public String getExtractedContent() { return extractedContent; }
    public String getRepositoryManifest() { return repositoryManifest; }
}
