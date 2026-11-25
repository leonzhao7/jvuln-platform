package com.jvuln.optchat;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jvuln.optchat")
public class OptChatProperties {
    private int viewBytes = 32768;
    private int nodeBytes = 512;
    private int sourceBytes = 100000;
    private int recallBytes = 4096;
    private int workers = 2;
    private int maxLoadedCves = 16;
    private long retryMs = 10000;
    private String compactorModel;

    public int getViewBytes() { return viewBytes; }
    public void setViewBytes(int value) { viewBytes = value; }
    public int getNodeBytes() { return nodeBytes; }
    public void setNodeBytes(int value) { nodeBytes = value; }
    public int getSourceBytes() { return sourceBytes; }
    public void setSourceBytes(int value) { sourceBytes = value; }
    public int getRecallBytes() { return recallBytes; }
    public void setRecallBytes(int value) { recallBytes = value; }
    public int getWorkers() { return workers; }
    public void setWorkers(int value) { workers = value; }
    public int getMaxLoadedCves() { return maxLoadedCves; }
    public void setMaxLoadedCves(int value) { maxLoadedCves = value; }
    public long getRetryMs() { return retryMs; }
    public void setRetryMs(long value) { retryMs = value; }
    public String getCompactorModel() { return compactorModel; }
    public void setCompactorModel(String value) { compactorModel = value; }

    public void validate() {
        if (viewBytes < 4096 || viewBytes > 1048576 || nodeBytes < 128
                || nodeBytes > viewBytes / 8 || sourceBytes < nodeBytes
                || recallBytes < 0 || recallBytes > viewBytes / 2
                || workers < 1 || workers > 16 || maxLoadedCves < 1 || retryMs < 10) {
            throw new IllegalArgumentException("Invalid OptChat memory budgets or worker limits");
        }
    }
}
