package com.gyeongjung.collector.application;

import com.gyeongjung.collector.application.port.out.CollectionGapStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

class InMemoryCollectionGapStore implements CollectionGapStore {

    final List<Opened> opened = new ArrayList<>();
    final List<Instant> closed = new ArrayList<>();
    // 열린 적 없는 갭을 닫으면 실제 저장소는 조용히 넘어가서, 시험에서는 바로 드러나게 던진다.
    private final Set<Instant> openStarts = new HashSet<>();
    boolean failOnOpen;
    boolean failOnReconcile;
    Optional<Instant> lastCollectedAt = Optional.empty();

    @Override
    public void open(Instant startedAt, String reason) {
        if (failOnOpen) {
            throw new IllegalStateException("DB 장애");
        }
        opened.add(new Opened(startedAt, reason));
        openStarts.add(startedAt);
    }

    @Override
    public void close(Instant startedAt, Instant endedAt) {
        if (!openStarts.remove(startedAt)) {
            throw new AssertionError("열린 적 없는 갭을 닫음: " + startedAt);
        }
        closed.add(endedAt);
    }

    @Override
    public void recordClosed(Instant startedAt, Instant endedAt, String reason) {
        open(startedAt, reason);
        close(startedAt, endedAt);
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
