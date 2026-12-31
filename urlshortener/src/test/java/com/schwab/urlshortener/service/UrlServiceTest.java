package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateUrlRequest;
import com.schwab.urlshortener.dto.CreateUrlResponse;
import com.schwab.urlshortener.exception.AliasAlreadyExistsException;
import com.schwab.urlshortener.exception.ShortUrlNotFoundException;
import com.schwab.urlshortener.model.ShortUrl;
import com.schwab.urlshortener.repository.ShortUrlRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UrlServiceTest {

    @Mock
    private ShortUrlRepository repository;

    private final CodeGeneratorService codeGeneratorService = new CodeGeneratorService();
    private ShortenerProperties properties;
    private UrlService urlService;

    @BeforeEach
    void setUp() {
        properties = new ShortenerProperties();
        properties.setBaseUrl("http://localhost:8080");
        properties.setCodeLength(7);
        properties.setCodeGenerationMaxAttempts(5);
        urlService = new UrlService(repository, codeGeneratorService, properties);
    }

    @Test
    void createShortUrl_generatesCodeAndPersists() {
        when(repository.existsById(anyString())).thenReturn(false);

        CreateUrlRequest request = new CreateUrlRequest("https://example.com/page", null, null);
        CreateUrlResponse response = urlService.createShortUrl(request, null);

        assertThat(response.code()).hasSize(7);
        assertThat(response.shortUrl()).isEqualTo("http://localhost:8080/" + response.code());
        assertThat(response.longUrl()).isEqualTo("https://example.com/page");
        verify(repository).save(any(ShortUrl.class));
    }

    @Test
    void createShortUrl_withCustomAlias_usesAliasWhenFree() {
        when(repository.existsById("my-alias")).thenReturn(false);

        CreateUrlRequest request = new CreateUrlRequest("https://example.com", "my-alias", null);
        CreateUrlResponse response = urlService.createShortUrl(request, null);

        assertThat(response.code()).isEqualTo("my-alias");
    }

    @Test
    void createShortUrl_withTakenAlias_throws() {
        when(repository.existsById("taken")).thenReturn(true);

        CreateUrlRequest request = new CreateUrlRequest("https://example.com", "taken", null);

        assertThatThrownBy(() -> urlService.createShortUrl(request, null))
                .isInstanceOf(AliasAlreadyExistsException.class);
    }

    @Test
    void createShortUrl_withIdempotencyKey_returnsExistingOnReplay() {
        ShortUrl existing = new ShortUrl("abc1234", "https://example.com", Instant.now(), null, "idem-key-1");
        when(repository.findByIdempotencyKey("idem-key-1")).thenReturn(Optional.of(existing));

        CreateUrlRequest request = new CreateUrlRequest("https://example.com", null, null);
        CreateUrlResponse response = urlService.createShortUrl(request, "idem-key-1");

        assertThat(response.code()).isEqualTo("abc1234");
        verify(repository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void resolve_expiredUrl_throwsNotFound() {
        ShortUrl expired = new ShortUrl("exp0001", "https://example.com", Instant.now().minusSeconds(3600),
                Instant.now().minusSeconds(60), null);
        when(repository.findById("exp0001")).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> urlService.resolve("exp0001"))
                .isInstanceOf(ShortUrlNotFoundException.class);
    }

    @Test
    void resolve_missingCode_throwsNotFound() {
        when(repository.findById("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> urlService.resolve("missing"))
                .isInstanceOf(ShortUrlNotFoundException.class);
    }
}
