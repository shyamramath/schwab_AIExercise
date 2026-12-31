package com.schwab.urlshortener.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.shortener")
public class ShortenerProperties {

    private String baseUrl = "http://localhost:8080";
    private int codeLength = 7;
    private int codeGenerationMaxAttempts = 5;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public int getCodeLength() {
        return codeLength;
    }

    public void setCodeLength(int codeLength) {
        this.codeLength = codeLength;
    }

    public int getCodeGenerationMaxAttempts() {
        return codeGenerationMaxAttempts;
    }

    public void setCodeGenerationMaxAttempts(int codeGenerationMaxAttempts) {
        this.codeGenerationMaxAttempts = codeGenerationMaxAttempts;
    }
}
