package com.schwab.urlshortener.repository;

import com.schwab.urlshortener.model.ClickEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ClickEventRepository extends JpaRepository<ClickEvent, Long> {

    List<ClickEvent> findByShortUrlCode(String shortUrlCode);

    long countByShortUrlCode(String shortUrlCode);
}
