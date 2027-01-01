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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShortLinkServiceTest {

    @Mock
    private ShortLinkRepository repository;

    @Mock
    private CodeGeneratorService codeGenerator;

    @Mock
    private IdempotencyService idempotencyService;

    private final ShortenerProperties properties = new ShortenerProperties(
        "http://short.ly", 7, 5, Set.of("api", "h2-console"), Duration.ofHours(24));

    private ShortLinkService newService() {
        return new ShortLinkService(repository, codeGenerator, properties, idempotencyService);
    }

    @Test
    void createShortLink_persistsGeneratedCodeAndReturnsShortUrlBuiltFromBaseUrl_whenNoAliasOrKeyGiven() {
        ShortLinkService service = newService();
        when(codeGenerator.generateUniqueCode()).thenReturn("abc1234");
        when(repository.save(any(ShortLink.class))).thenAnswer(invocation -> invocation.getArgument(0));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", null);

        ShortLinkResponse response = service.createShortLink(request, null);

        assertThat(response.code()).isEqualTo("abc1234");
        assertThat(response.shortUrl()).isEqualTo("http://short.ly/abc1234");
        assertThat(response.longUrl()).isEqualTo("https://example.com/page");
        assertThat(response.createdAt()).isNotNull();
        verify(repository).save(any(ShortLink.class));
        verify(idempotencyService, never()).recordSuccess(any(), any(), any());
    }

    @Test
    void createShortLink_usesCallerSuppliedAliasVerbatim_whenAliasIsAvailable() {
        ShortLinkService service = newService();
        when(repository.existsByCode("my-alias")).thenReturn(false);
        when(repository.save(any(ShortLink.class))).thenAnswer(invocation -> invocation.getArgument(0));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", "my-alias");

        ShortLinkResponse response = service.createShortLink(request, null);

        assertThat(response.code()).isEqualTo("my-alias");
        verify(codeGenerator, never()).generateUniqueCode();
    }

    @Test
    void createShortLink_throwsReservedAliasException_whenAliasIsReserved() {
        ShortLinkService service = newService();
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", "api");

        assertThatThrownBy(() -> service.createShortLink(request, null))
            .isInstanceOf(ReservedAliasException.class)
            .hasMessageContaining("api");
        verify(repository, never()).save(any(ShortLink.class));
    }

    @Test
    void createShortLink_throwsAliasAlreadyExistsException_whenAliasIsTaken() {
        ShortLinkService service = newService();
        when(repository.existsByCode("taken")).thenReturn(true);
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", "taken");

        assertThatThrownBy(() -> service.createShortLink(request, null))
            .isInstanceOf(AliasAlreadyExistsException.class)
            .hasMessageContaining("taken");
        verify(repository, never()).save(any(ShortLink.class));
    }

    @Test
    void createShortLink_recordsSuccessUnderIdempotencyKey_whenKeyIsGivenAndNoExistingRecord() {
        ShortLinkService service = newService();
        when(codeGenerator.generateUniqueCode()).thenReturn("abc1234");
        ShortLink saved = new ShortLink("abc1234", "https://example.com/page", Instant.now());
        when(repository.save(any(ShortLink.class))).thenReturn(saved);
        when(idempotencyService.computeFingerprint(any(CreateShortLinkRequest.class))).thenReturn("fingerprint-1");
        when(idempotencyService.findRecord("key-1")).thenReturn(Optional.empty());
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", null);

        service.createShortLink(request, "key-1");

        verify(idempotencyService).recordSuccess(eq("key-1"), eq("fingerprint-1"), any());
    }

    @Test
    void createShortLink_doesNotTouchIdempotencyService_whenKeyIsBlank() {
        ShortLinkService service = newService();
        when(codeGenerator.generateUniqueCode()).thenReturn("abc1234");
        when(repository.save(any(ShortLink.class))).thenAnswer(invocation -> invocation.getArgument(0));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page", null);

        service.createShortLink(request, "   ");

        verify(idempotencyService, never()).computeFingerprint(any(CreateShortLinkRequest.class));
        verify(idempotencyService, never()).recordSuccess(any(), any(), any());
    }

    @Test
    void createShortLink_replaysOriginalResponse_whenKeyMatchesUnexpiredRecordWithSameFingerprint() {
        ShortLinkService service = newService();
        ShortLink original = new ShortLink("orig123", "https://example.com/original", Instant.now());
        IdempotencyKey record = new IdempotencyKey("key-1", "fingerprint-1", 42L, Instant.now());
        when(idempotencyService.computeFingerprint(any(CreateShortLinkRequest.class))).thenReturn("fingerprint-1");
        when(idempotencyService.findRecord("key-1")).thenReturn(Optional.of(record));
        when(idempotencyService.isExpired(record, properties.idempotencyKeyTtl())).thenReturn(false);
        when(repository.findById(42L)).thenReturn(Optional.of(original));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/original", null);

        ShortLinkResponse response = service.createShortLink(request, "key-1");

        assertThat(response.code()).isEqualTo("orig123");
        verify(repository, never()).save(any(ShortLink.class));
        verify(idempotencyService, never()).recordSuccess(any(), any(), any());
    }

    @Test
    void createShortLink_throwsIdempotencyKeyConflictException_whenFingerprintDiffersFromStoredRecord() {
        ShortLinkService service = newService();
        IdempotencyKey record = new IdempotencyKey("key-1", "fingerprint-old", 42L, Instant.now());
        when(idempotencyService.computeFingerprint(any(CreateShortLinkRequest.class))).thenReturn("fingerprint-new");
        when(idempotencyService.findRecord("key-1")).thenReturn(Optional.of(record));
        when(idempotencyService.isExpired(record, properties.idempotencyKeyTtl())).thenReturn(false);
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/changed", null);

        assertThatThrownBy(() -> service.createShortLink(request, "key-1"))
            .isInstanceOf(IdempotencyKeyConflictException.class)
            .hasMessageContaining("key-1");
        verify(repository, never()).save(any(ShortLink.class));
    }

    @Test
    void createShortLink_treatsExpiredRecordAsAbsent_andCreatesFreshLink() {
        ShortLinkService service = newService();
        IdempotencyKey record = new IdempotencyKey("key-1", "fingerprint-old", 42L, Instant.now());
        when(idempotencyService.computeFingerprint(any(CreateShortLinkRequest.class))).thenReturn("fingerprint-old");
        when(idempotencyService.findRecord("key-1")).thenReturn(Optional.of(record));
        when(idempotencyService.isExpired(record, properties.idempotencyKeyTtl())).thenReturn(true);
        when(codeGenerator.generateUniqueCode()).thenReturn("fresh99");
        ShortLink saved = new ShortLink("fresh99", "https://example.com/new", Instant.now());
        when(repository.save(any(ShortLink.class))).thenReturn(saved);
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/new", null);

        ShortLinkResponse response = service.createShortLink(request, "key-1");

        assertThat(response.code()).isEqualTo("fresh99");
        verify(idempotencyService).recordSuccess(eq("key-1"), eq("fingerprint-old"), any());
    }

    @Test
    void resolve_returnsLongUrl_whenCodeExists() {
        ShortLinkService service = newService();
        ShortLink link = new ShortLink("abc1234", "https://example.com/target", Instant.now());
        when(repository.findByCode("abc1234")).thenReturn(Optional.of(link));

        String longUrl = service.resolve("abc1234");

        assertThat(longUrl).isEqualTo("https://example.com/target");
    }

    @Test
    void resolve_throwsShortLinkNotFoundException_whenCodeIsUnknown() {
        ShortLinkService service = newService();
        when(repository.findByCode("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve("missing"))
            .isInstanceOf(ShortLinkNotFoundException.class)
            .hasMessageContaining("missing");
    }
}
