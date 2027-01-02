package com.gyeongjung.passage.application;

import java.time.Instant;
import java.time.LocalDate;

// 판정하지 않는 통과는 scheduledAt이 null이다. 진입과 도착 중 아직 보지 못한 쪽도 null이다.
public record Passage(
        LocalDate serviceDate,
        String trainNo,
        String stationCode,
        Instant scheduledAt,
        Instant enteredAt,
        Instant arrivedAt) {

    Passage withScheduledAt(Instant time) {
        return new Passage(serviceDate, trainNo, stationCode, time, enteredAt, arrivedAt);
    }
}
