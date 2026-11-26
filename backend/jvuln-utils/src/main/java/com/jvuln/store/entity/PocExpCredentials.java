package com.jvuln.store.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;

import javax.persistence.Column;
import javax.persistence.Entity;
import javax.persistence.Id;
import javax.persistence.Table;

@Entity
@Table(name = "poc_exp_credentials")
public class PocExpCredentials {

    @Id
    private Long id = 1L;

    @JsonIgnore
    @Column(name = "tavily_api_key", length = 2000)
    private String tavilyApiKey;

    @JsonIgnore
    @Column(name = "mineru_api_token", length = 2000)
    private String mineruApiToken;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTavilyApiKey() { return tavilyApiKey; }
    public void setTavilyApiKey(String tavilyApiKey) { this.tavilyApiKey = tavilyApiKey; }
    public String getMineruApiToken() { return mineruApiToken; }
    public void setMineruApiToken(String mineruApiToken) { this.mineruApiToken = mineruApiToken; }

    @Override
    public String toString() {
        return "PocExpCredentials{id=" + id + ", tavilyApiKey='***', mineruApiToken='***'}";
    }
}
