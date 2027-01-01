package com.gyeongjung.passage.application;

import java.time.Instant;
import java.time.LocalDate;

// 진입과 도착 중 아직 보지 못한 쪽은 null이다.
public record Passage(
        LocalDate serviceDate,
        String trainNo,
        String stationCode,
        Instant enteredAt,
        Instant arrivedAt) {}
