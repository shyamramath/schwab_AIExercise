package com.schwab.urlshortener.controller;

import com.schwab.urlshortener.model.ShortUrl;
import com.schwab.urlshortener.service.AnalyticsService;
import com.schwab.urlshortener.service.UrlService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
public class RedirectController {

    private final UrlService urlService;
    private final AnalyticsService analyticsService;

    public RedirectController(UrlService urlService, AnalyticsService analyticsService) {
        this.urlService = urlService;
        this.analyticsService = analyticsService;
    }

    @GetMapping("/{code:[A-Za-z0-9_-]{3,32}}")
    public ResponseEntity<Void> redirect(@PathVariable String code, HttpServletRequest request) {
        ShortUrl shortUrl = urlService.resolve(code);

        analyticsService.recordClick(code, request.getHeader("Referer"), request.getHeader("User-Agent"));

        return ResponseEntity.status(302)
                .location(URI.create(shortUrl.getLongUrl()))
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .build();
    }
}
