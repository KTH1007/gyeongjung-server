package com.gyeongjung.collector.application.port.out;

import com.gyeongjung.collector.PositionEvent;
import java.time.Instant;
import java.util.List;

public record PositionSnapshot(Instant fetchedAt, List<PositionEvent> events, int skippedRows) {

    public PositionSnapshot {
        events = List.copyOf(events);
    }
}
