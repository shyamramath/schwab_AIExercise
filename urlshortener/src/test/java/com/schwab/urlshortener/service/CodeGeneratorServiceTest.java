package com.schwab.urlshortener.service;

import com.schwab.urlshortener.config.ShortenerProperties;
import com.schwab.urlshortener.exception.CodeGenerationException;
import com.schwab.urlshortener.repository.ShortLinkRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CodeGeneratorServiceTest {

    @Mock
    private ShortLinkRepository repository;

    private static ShortenerProperties properties(int codeLength, int maxAttempts) {
        return new ShortenerProperties(
            "http://localhost:8080", codeLength, maxAttempts, Set.of(), Duration.ofHours(24));
    }

    @Test
    void generateUniqueCode_returnsCandidateOfConfiguredLength_whenFirstAttemptIsUnique() {
        CodeGeneratorService service = new CodeGeneratorService(repository, properties(7, 5));
        when(repository.existsByCode(anyString())).thenReturn(false);

        String code = service.generateUniqueCode();

        assertThat(code).hasSize(7);
        assertThat(code).matches("^[0-9a-zA-Z]+$");
    }

    @Test
    void generateUniqueCode_respectsConfiguredCodeLength() {
        CodeGeneratorService service = new CodeGeneratorService(repository, properties(12, 5));
        when(repository.existsByCode(anyString())).thenReturn(false);

        String code = service.generateUniqueCode();

        assertThat(code).hasSize(12);
    }

    @Test
    void generateUniqueCode_retriesUntilAnUnusedCandidateIsFound() {
        CodeGeneratorService service = new CodeGeneratorService(repository, properties(7, 5));
        when(repository.existsByCode(anyString())).thenReturn(true, true, false);

        String code = service.generateUniqueCode();

        assertThat(code).isNotBlank();
        verify(repository, times(3)).existsByCode(anyString());
    }

    @Test
    void generateUniqueCode_throwsCodeGenerationException_afterExhaustingAllAttempts() {
        CodeGeneratorService service = new CodeGeneratorService(repository, properties(7, 3));
        when(repository.existsByCode(anyString())).thenReturn(true);

        assertThatThrownBy(service::generateUniqueCode)
            .isInstanceOf(CodeGenerationException.class)
            .hasMessageContaining("3 attempts");
        verify(repository, times(3)).existsByCode(anyString());
    }
}
