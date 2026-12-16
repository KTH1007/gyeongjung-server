package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionEventStore;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

class InMemoryPositionEventStore implements PositionEventStore {

    private final Set<List<Object>> keys = new HashSet<>();

    @Override
    public List<PositionEvent> saveNewOnly(List<PositionEvent> events, Instant polledAt) {
        return events.stream().filter(event -> keys.add(key(event))).toList();
    }

    int count() {
        return keys.size();
    }

    private static List<Object> key(PositionEvent event) {
        return List.of(event.trainNo(), event.stationId(), event.status(), event.receivedAt());
    }
}
