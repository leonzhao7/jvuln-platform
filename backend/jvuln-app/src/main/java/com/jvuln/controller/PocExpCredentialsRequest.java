package com.jvuln.controller;

import javax.validation.constraints.Size;

public class PocExpCredentialsRequest {

    @Size(max = 2000)
    private String tavilyApiKey;
    @Size(max = 2000)
    private String mineruApiToken;
    private boolean clearTavily;
    private boolean clearMineru;

    public String getTavilyApiKey() { return tavilyApiKey; }
    public void setTavilyApiKey(String tavilyApiKey) { this.tavilyApiKey = tavilyApiKey; }
    public String getMineruApiToken() { return mineruApiToken; }
    public void setMineruApiToken(String mineruApiToken) { this.mineruApiToken = mineruApiToken; }
    public boolean isClearTavily() { return clearTavily; }
    public void setClearTavily(boolean clearTavily) { this.clearTavily = clearTavily; }
    public boolean isClearMineru() { return clearMineru; }
    public void setClearMineru(boolean clearMineru) { this.clearMineru = clearMineru; }
}
