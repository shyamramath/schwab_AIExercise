package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.dto.CreateShortLinkRequest;
import com.schwab.urlshortener.dto.ShortLinkResponse;
import com.schwab.urlshortener.exception.ShortLinkNotFoundException;
import com.schwab.urlshortener.model.ShortLink;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShortLinkServiceTest {

    @Mock
    private ShortLinkRepository repository;

    @Mock
    private CodeGeneratorService codeGenerator;

    private final ShortenerProperties properties = new ShortenerProperties("http://short.ly", 7, 5);

    @Test
    void createShortLink_persistsGeneratedCodeAndReturnsShortUrlBuiltFromBaseUrl() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        when(codeGenerator.generateUniqueCode()).thenReturn("abc1234");
        when(repository.save(any(ShortLink.class))).thenAnswer(invocation -> invocation.getArgument(0));
        CreateShortLinkRequest request = new CreateShortLinkRequest("https://example.com/page");

        ShortLinkResponse response = service.createShortLink(request);

        assertThat(response.code()).isEqualTo("abc1234");
        assertThat(response.shortUrl()).isEqualTo("http://short.ly/abc1234");
        assertThat(response.longUrl()).isEqualTo("https://example.com/page");
        assertThat(response.createdAt()).isNotNull();
        verify(repository).save(any(ShortLink.class));
    }

    @Test
    void resolve_returnsLongUrl_whenCodeExists() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        ShortLink link = new ShortLink("abc1234", "https://example.com/target", Instant.now());
        when(repository.findByCode("abc1234")).thenReturn(Optional.of(link));

        String longUrl = service.resolve("abc1234");

        assertThat(longUrl).isEqualTo("https://example.com/target");
    }

    @Test
    void resolve_throwsShortLinkNotFoundException_whenCodeIsUnknown() {
        ShortLinkService service = new ShortLinkService(repository, codeGenerator, properties);
        when(repository.findByCode("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resolve("missing"))
            .isInstanceOf(ShortLinkNotFoundException.class)
            .hasMessageContaining("missing");
    }
}
