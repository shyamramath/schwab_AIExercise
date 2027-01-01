package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Owns the behaviour and transaction boundaries for creating and resolving short links.
 */
@Service
public class ShortLinkService {

    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final ShortenerProperties properties;

    public ShortLinkService(
        ShortLinkRepository repository,
        CodeGeneratorService codeGenerator,
        ShortenerProperties properties
    ) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.properties = properties;
    }

    /**
     * Generates a unique code for the given long URL and persists the mapping.
     *
     * @throws com.schwab.urlshortener.exception.CodeGenerationException if a unique code
     *         cannot be produced within the configured number of attempts
     */
    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request) {
        String code = codeGenerator.generateUniqueCode();
        ShortLink saved = repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
        return toResponse(saved);
    }

    /**
     * Looks up the long URL for a short code.
     *
     * @throws ShortLinkNotFoundException if no link exists for the given code
     */
    @Transactional(readOnly = true)
    public String resolve(String code) {
        ShortLink link = repository.findByCode(code)
            .orElseThrow(() -> new ShortLinkNotFoundException(code));
        return link.getLongUrl();
    }

    private ShortLinkResponse toResponse(ShortLink link) {
        String shortUrl = properties.baseUrl() + "/" + link.getCode();
        return new ShortLinkResponse(link.getCode(), shortUrl, link.getLongUrl(), link.getCreatedAt());
    }
}
