package com.gyeongjung.collector;

import java.time.Instant;

public record PositionEvent(
        String trainNo,
        String stationId,
        String stationName,
        TrainStatus status,
        Direction direction,
        String destinationId,
        String destinationName,
        boolean express,
        boolean lastCar,
        Instant receivedAt) {}
