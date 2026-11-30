package com.jvuln.store.entity;

import javax.persistence.*;
import javax.validation.constraints.Max;
import javax.validation.constraints.Min;

@Entity
@Table(name = "proxy_settings")
public class ProxySettings {
    public static final int DEFAULT_URL_CONNECT_TIMEOUT = 5000;
    public static final int DEFAULT_URL_READ_TIMEOUT = 8000;
    public static final int DEFAULT_LLM_TIMEOUT = 300000;
    public static final int DEFAULT_HTTP_MAX_RETRIES = 3;
    public static final int MAX_HTTP_RETRIES = 10;

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "proxy_settings_seq")
    @SequenceGenerator(name = "proxy_settings_seq", sequenceName = "proxy_settings_seq", allocationSize = 1, initialValue = 1)
    private Long id;

    @Column(name = "proxy_type", length = 20)
    private String proxyType = "NONE";

    @Column(name = "proxy_host", length = 200)
    private String proxyHost;

    @Column(name = "proxy_port")
    private Integer proxyPort;

    @Column(name = "proxy_scope", length = 50)
    private String proxyScope = "url";

    @Column(name = "llm_proxy_type", length = 20)
    private String llmProxyType;

    @Column(name = "llm_proxy_host", length = 200)
    private String llmProxyHost;

    @Column(name = "llm_proxy_port")
    private Integer llmProxyPort;

    @Column(name = "url_connect_timeout")
    @Min(1)
    private Integer urlConnectTimeout = DEFAULT_URL_CONNECT_TIMEOUT;

    @Column(name = "url_read_timeout")
    @Min(1)
    private Integer urlReadTimeout = DEFAULT_URL_READ_TIMEOUT;

    @Column(name = "llm_connect_timeout")
    @Min(1)
    private Integer llmConnectTimeout;

    @Column(name = "llm_timeout")
    @Min(1)
    private Integer llmTimeout = DEFAULT_LLM_TIMEOUT;

    @Column(name = "http_max_retries")
    @Min(0)
    @Max(MAX_HTTP_RETRIES)
    private Integer httpMaxRetries;

    @Column(name = "llm_max_retries")
    @Min(0)
    @Max(MAX_HTTP_RETRIES)
    private Integer llmMaxRetries;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getProxyType() { return proxyType; }
    public void setProxyType(String proxyType) { this.proxyType = proxyType; }
    public String getProxyHost() { return proxyHost; }
    public void setProxyHost(String proxyHost) { this.proxyHost = proxyHost; }
    public Integer getProxyPort() { return proxyPort; }
    public void setProxyPort(Integer proxyPort) { this.proxyPort = proxyPort; }
    public String getProxyScope() { return proxyScope; }
    public void setProxyScope(String proxyScope) { this.proxyScope = proxyScope; }
    public String getLlmProxyType() { return llmProxyType; }
    public void setLlmProxyType(String llmProxyType) { this.llmProxyType = llmProxyType; }
    public String getLlmProxyHost() { return llmProxyHost; }
    public void setLlmProxyHost(String llmProxyHost) { this.llmProxyHost = llmProxyHost; }
    public Integer getLlmProxyPort() { return llmProxyPort; }
    public void setLlmProxyPort(Integer llmProxyPort) { this.llmProxyPort = llmProxyPort; }
    public Integer getUrlConnectTimeout() { return urlConnectTimeout; }
    public void setUrlConnectTimeout(Integer urlConnectTimeout) { this.urlConnectTimeout = urlConnectTimeout; }
    public Integer getUrlReadTimeout() { return urlReadTimeout; }
    public void setUrlReadTimeout(Integer urlReadTimeout) { this.urlReadTimeout = urlReadTimeout; }
    public Integer getLlmConnectTimeout() { return llmConnectTimeout; }
    public void setLlmConnectTimeout(Integer llmConnectTimeout) { this.llmConnectTimeout = llmConnectTimeout; }
    public Integer getLlmTimeout() { return llmTimeout; }
    public void setLlmTimeout(Integer llmTimeout) { this.llmTimeout = llmTimeout; }
    public Integer getHttpMaxRetries() { return httpMaxRetries; }
    public void setHttpMaxRetries(Integer httpMaxRetries) { this.httpMaxRetries = httpMaxRetries; }
    public Integer getLlmMaxRetries() { return llmMaxRetries; }
    public void setLlmMaxRetries(Integer llmMaxRetries) { this.llmMaxRetries = llmMaxRetries; }

    @Override
    public String toString() {
        return "ProxySettings{" +
                "id=" + id +
                ", proxyType='" + proxyType + '\'' +
                ", proxyHost='" + proxyHost + '\'' +
                ", proxyPort=" + proxyPort +
                ", proxyScope='" + proxyScope + '\'' +
                ", urlConnectTimeout=" + urlConnectTimeout +
                ", urlReadTimeout=" + urlReadTimeout +
                ", llmTimeout=" + llmTimeout +
                ", httpMaxRetries=" + httpMaxRetries +
                ", llmMaxRetries=" + llmMaxRetries +
                '}';
    }
}
