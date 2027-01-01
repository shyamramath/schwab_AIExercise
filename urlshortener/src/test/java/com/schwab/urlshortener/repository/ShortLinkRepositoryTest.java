package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.ShortLink;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class ShortLinkRepositoryTest {

    @Autowired
    private ShortLinkRepository repository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void findByCode_returnsStoredLink_whenCodeExists() {
        entityManager.persistAndFlush(new ShortLink("abc1234", "https://example.com", Instant.now()));

        Optional<ShortLink> found = repository.findByCode("abc1234");

        assertThat(found).isPresent();
        assertThat(found.get().getLongUrl()).isEqualTo("https://example.com");
    }

    @Test
    void findByCode_returnsEmpty_whenCodeDoesNotExist() {
        Optional<ShortLink> found = repository.findByCode("missing");

        assertThat(found).isEmpty();
    }

    @Test
    void existsByCode_returnsTrue_whenCodeIsTaken() {
        entityManager.persistAndFlush(new ShortLink("taken12", "https://example.com", Instant.now()));

        assertThat(repository.existsByCode("taken12")).isTrue();
    }

    @Test
    void existsByCode_returnsFalse_whenCodeIsAvailable() {
        assertThat(repository.existsByCode("free123")).isFalse();
    }
}
