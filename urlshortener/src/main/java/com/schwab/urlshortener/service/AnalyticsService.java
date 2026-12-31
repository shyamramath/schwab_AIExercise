package com.schwab.urlshortener.service;

import com.schwab.urlshortener.dto.AnalyticsResponse;
import com.schwab.urlshortener.model.ClickEvent;
import com.schwab.urlshortener.repository.ClickEventRepository;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class AnalyticsService {

    private static final int TOP_REFERRERS_LIMIT = 5;

    private final ClickEventRepository clickEventRepository;

    public AnalyticsService(ClickEventRepository clickEventRepository) {
        this.clickEventRepository = clickEventRepository;
    }

    /**
     * Recorded off the redirect hot path so analytics bookkeeping never adds
     * latency to the 302 response the caller is waiting on.
     */
    @Async
    public void recordClick(String code, String referrer, String userAgent) {
        clickEventRepository.save(new ClickEvent(code, Instant.now(), referrer, userAgent));
    }

    public AnalyticsResponse getAnalytics(String code) {
        List<ClickEvent> events = clickEventRepository.findByShortUrlCode(code);

        long clickCount = events.size();
        Instant lastAccessedAt = events.stream()
                .map(ClickEvent::getClickedAt)
                .max(Comparator.naturalOrder())
                .orElse(null);

        Map<String, Long> topReferrers = events.stream()
                .map(e -> e.getReferrer() == null || e.getReferrer().isBlank() ? "direct" : e.getReferrer())
                .collect(Collectors.groupingBy(r -> r, Collectors.counting()))
                .entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(TOP_REFERRERS_LIMIT)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue,
                        (a, b) -> a, LinkedHashMap::new));

        return new AnalyticsResponse(code, clickCount, lastAccessedAt, topReferrers);
    }
}
