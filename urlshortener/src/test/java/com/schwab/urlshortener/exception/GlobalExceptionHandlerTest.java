package com.schwab.urlshortener.exception;

import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;

import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleNotFound_mapsToNotFoundStatusWithExceptionMessage() {
        ProblemDetail detail = handler.handleNotFound(new ShortLinkNotFoundException("abc123"));

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(detail.getDetail()).isEqualTo("No short link found for code: abc123");
    }

    @Test
    void handleGenerationExhausted_mapsToServiceUnavailableStatusWithExceptionMessage() {
        ProblemDetail detail = handler.handleGenerationExhausted(new CodeGenerationException("no codes left"));

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(detail.getDetail()).isEqualTo("no codes left");
    }

    @Test
    void handleValidation_mapsFieldErrorsToBadRequestDetail() throws NoSuchMethodException {
        MethodParameter parameter = new MethodParameter(
            DummyTarget.class.getDeclaredMethod("dummy", String.class), 0);
        BeanPropertyBindingResult bindingResult =
            new BeanPropertyBindingResult(new Object(), "createShortLinkRequest");
        bindingResult.addError(new FieldError(
            "createShortLinkRequest", "longUrl", "longUrl must not be blank"));
        MethodArgumentNotValidException ex = new MethodArgumentNotValidException(parameter, bindingResult);

        ProblemDetail detail = handler.handleValidation(ex);

        assertThat(detail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(detail.getDetail()).isEqualTo("longUrl: longUrl must not be blank");
    }

    private static class DummyTarget {
        void dummy(String arg) {
        }
    }
}
