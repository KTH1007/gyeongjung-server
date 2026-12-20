package com.gyeongjung.collector.application;

import com.gyeongjung.collector.application.port.out.CollectionGapStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

class InMemoryCollectionGapStore implements CollectionGapStore {

    final List<Opened> opened = new ArrayList<>();
    final List<Instant> closed = new ArrayList<>();
    boolean failOnOpen;
    boolean failOnReconcile;
    Optional<Instant> lastCollectedAt = Optional.empty();

    @Override
    public void open(Instant startedAt, String reason) {
        if (failOnOpen) {
            throw new IllegalStateException("DB 장애");
        }
        opened.add(new Opened(startedAt, reason));
    }

    @Override
    public void closeOpen(Instant endedAt) {
        closed.add(endedAt);
    }

    @Override
    public Optional<Instant> latestOpenStart() {
        if (failOnReconcile) {
            throw new IllegalStateException("DB 장애");
        }
        return Optional.empty();
    }

    @Override
    public Optional<Instant> lastCollectedBefore(Instant before) {
        return lastCollectedAt.filter(at -> at.isBefore(before));
    }

    record Opened(Instant startedAt, String reason) {}
}
