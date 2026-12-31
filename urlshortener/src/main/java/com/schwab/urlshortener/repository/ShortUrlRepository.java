package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.ShortUrl;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ShortUrlRepository extends JpaRepository<ShortUrl, String> {

    Optional<ShortUrl> findByIdempotencyKey(String idempotencyKey);
}
