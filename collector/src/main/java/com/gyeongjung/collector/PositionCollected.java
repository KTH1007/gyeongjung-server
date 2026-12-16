package com.gyeongjung.collector;

import java.time.Instant;
import java.util.List;

public record PositionCollected(Instant polledAt, List<PositionEvent> newEvents) {

    public PositionCollected {
        newEvents = List.copyOf(newEvents);
    }
}
