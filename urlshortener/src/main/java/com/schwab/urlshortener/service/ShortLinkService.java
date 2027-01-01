package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.AliasAlreadyExistsException;
import com.schwab.urlshortener.exception.IdempotencyKeyConflictException;
import com.schwab.urlshortener.exception.ReservedAliasException;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.IdempotencyKey;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Owns the behaviour and transaction boundaries for creating and resolving short links,
 * including optional caller-supplied aliases and idempotent retries.
 */
@Service
public class ShortLinkService {

    private final ShortLinkRepository repository;
    private final CodeGeneratorService codeGenerator;
    private final ShortenerProperties properties;
    private final IdempotencyService idempotencyService;

    public ShortLinkService(
        ShortLinkRepository repository,
        CodeGeneratorService codeGenerator,
        ShortenerProperties properties,
        IdempotencyService idempotencyService
    ) {
        this.repository = repository;
        this.codeGenerator = codeGenerator;
        this.properties = properties;
        this.idempotencyService = idempotencyService;
    }

    /**
     * Creates a short link for the given request, optionally guarded by an idempotency key.
     *
     * <p>When {@code idempotencyKey} is non-blank and refers to an unexpired record whose stored
     * fingerprint matches this request's body, the original response is replayed verbatim and no
     * new link is created. When the key is present but the fingerprint differs, the request is
     * rejected. When the key is absent, blank, not found, or expired, the request is processed as
     * a fresh creation attempt. A record is written under the key only after a successful
     * creation, in this same transaction; a failed attempt leaves no record.
     *
     * @throws ReservedAliasException if the caller-supplied alias is on the reserved list
     * @throws AliasAlreadyExistsException if the caller-supplied alias is already bound to a link
     * @throws IdempotencyKeyConflictException if the key is reused with a different body
     * @throws com.schwab.urlshortener.exception.CodeGenerationException if no alias was supplied
     *         and a unique code cannot be produced within the configured number of attempts
     */
    @Transactional
    public ShortLinkResponse createShortLink(CreateShortLinkRequest request, String idempotencyKey) {
        boolean hasKey = idempotencyKey != null && !idempotencyKey.isBlank();
        String fingerprint = hasKey ? idempotencyService.computeFingerprint(request) : null;

        if (hasKey) {
            Optional<ShortLinkResponse> replay = tryReplay(idempotencyKey, fingerprint);
            if (replay.isPresent()) {
                return replay.get();
            }
        }

        ShortLink link = createNewLink(request);

        if (hasKey) {
            idempotencyService.recordSuccess(idempotencyKey, fingerprint, link.getId());
        }

        return toResponse(link);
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

    private Optional<ShortLinkResponse> tryReplay(String idempotencyKey, String fingerprint) {
        Optional<IdempotencyKey> existing = idempotencyService.findRecord(idempotencyKey);
        if (existing.isEmpty() || idempotencyService.isExpired(existing.get(), properties.idempotencyKeyTtl())) {
            return Optional.empty();
        }

        IdempotencyKey record = existing.get();
        if (!record.getFingerprint().equals(fingerprint)) {
            throw new IdempotencyKeyConflictException(idempotencyKey);
        }

        ShortLink original = repository.findById(record.getShortLinkId())
            .orElseThrow(() -> new IllegalStateException(
                "idempotency record references missing short link id " + record.getShortLinkId()));
        return Optional.of(toResponse(original));
    }

    private ShortLink createNewLink(CreateShortLinkRequest request) {
        String code = resolveCode(request.alias());
        return repository.save(new ShortLink(code, request.longUrl(), Instant.now()));
    }

    private String resolveCode(String alias) {
        if (alias == null) {
            return codeGenerator.generateUniqueCode();
        }
        if (properties.reservedAliases().contains(alias)) {
            throw new ReservedAliasException(alias);
        }
        if (repository.existsByCode(alias)) {
            throw new AliasAlreadyExistsException(alias);
        }
        return alias;
    }

    private ShortLinkResponse toResponse(ShortLink link) {
        String shortUrl = properties.baseUrl() + "/" + link.getCode();
        return new ShortLinkResponse(link.getCode(), shortUrl, link.getLongUrl(), link.getCreatedAt());
    }
}
