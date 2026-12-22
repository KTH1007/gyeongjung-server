package com.gyeongjung.collector.application;

import com.gyeongjung.collector.application.port.out.PollMetrics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

class InMemoryPollMetrics implements PollMetrics {

    private final List<CollectResult> polled = new ArrayList<>();
    private Instant lastFetchedAt;
    private int failures;

    @Override
    public void recordPolled(CollectResult result, Instant fetchedAt) {
        polled.add(result);
        lastFetchedAt = fetchedAt;
    }

    @Override
    public void recordFailed() {
        failures++;
    }

    List<CollectResult> polled() {
        return polled;
    }

    Instant lastFetchedAt() {
        return lastFetchedAt;
    }

    int failures() {
        return failures;
    }
}
