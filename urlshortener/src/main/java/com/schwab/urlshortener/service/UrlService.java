package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.CachingConfig;
import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateUrlRequest;
import com.schwab.urlshortener.dto.CreateUrlResponse;
import com.schwab.urlshortener.dto.UrlMetadataResponse;
import com.schwab.urlshortener.exception.AliasAlreadyExistsException;
import com.schwab.urlshortener.exception.ShortUrlNotFoundException;
import com.schwab.urlshortener.model.ShortUrl;
import com.schwab.urlshortener.repository.ShortUrlRepository;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class UrlService {

    private final ShortUrlRepository repository;
    private final CodeGeneratorService codeGeneratorService;
    private final ShortenerProperties properties;

    public UrlService(ShortUrlRepository repository, CodeGeneratorService codeGeneratorService,
                       ShortenerProperties properties) {
        this.repository = repository;
        this.codeGeneratorService = codeGeneratorService;
        this.properties = properties;
    }

    @Transactional
    public CreateUrlResponse createShortUrl(CreateUrlRequest request, String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<ShortUrl> existing = repository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                return toCreateResponse(existing.get());
            }
        }

        String code = resolveCode(request.customAlias());
        Instant now = Instant.now();
        Instant expiresAt = request.expiresInSeconds() != null
                ? now.plusSeconds(request.expiresInSeconds())
                : null;

        ShortUrl shortUrl = new ShortUrl(code, request.longUrl(), now, expiresAt, idempotencyKey);
        repository.save(shortUrl);
        return toCreateResponse(shortUrl);
    }

    private String resolveCode(String customAlias) {
        if (customAlias != null && !customAlias.isBlank()) {
            if (repository.existsById(customAlias)) {
                throw new AliasAlreadyExistsException(customAlias);
            }
            return customAlias;
        }

        int attempts = properties.getCodeGenerationMaxAttempts();
        for (int i = 0; i < attempts; i++) {
            String candidate = codeGeneratorService.generate(properties.getCodeLength());
            if (!repository.existsById(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException(
                "Unable to generate a unique short code after " + attempts + " attempts");
    }

    @Cacheable(cacheNames = CachingConfig.SHORT_URL_CACHE, key = "#code")
    public ShortUrl resolve(String code) {
        ShortUrl shortUrl = repository.findById(code)
                .orElseThrow(() -> new ShortUrlNotFoundException(code));
        if (!shortUrl.isActive() || shortUrl.isExpired(Instant.now())) {
            throw new ShortUrlNotFoundException(code);
        }
        return shortUrl;
    }

    public UrlMetadataResponse getMetadata(String code) {
        ShortUrl shortUrl = repository.findById(code)
                .orElseThrow(() -> new ShortUrlNotFoundException(code));
        return toMetadataResponse(shortUrl);
    }

    @Transactional
    @CacheEvict(cacheNames = CachingConfig.SHORT_URL_CACHE, key = "#code")
    public void deactivate(String code) {
        ShortUrl shortUrl = repository.findById(code)
                .orElseThrow(() -> new ShortUrlNotFoundException(code));
        shortUrl.setActive(false);
        repository.save(shortUrl);
    }

    private CreateUrlResponse toCreateResponse(ShortUrl shortUrl) {
        return new CreateUrlResponse(
                shortUrl.getCode(),
                properties.getBaseUrl() + "/" + shortUrl.getCode(),
                shortUrl.getLongUrl(),
                shortUrl.getCreatedAt(),
                shortUrl.getExpiresAt());
    }

    private UrlMetadataResponse toMetadataResponse(ShortUrl shortUrl) {
        return new UrlMetadataResponse(
                shortUrl.getCode(),
                shortUrl.getLongUrl(),
                shortUrl.getCreatedAt(),
                shortUrl.getExpiresAt(),
                shortUrl.isActive());
    }
}
