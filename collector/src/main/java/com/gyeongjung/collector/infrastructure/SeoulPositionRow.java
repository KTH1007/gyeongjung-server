package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.shared.AppTimeZone;
import java.util.NoSuchElementException;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

// 모르는 값을 추측해 채우면 잘못된 위치가 조용히 저장되므로 행을 버린다.
final class SeoulPositionRow {

    private SeoulPositionRow() {}

    static Optional<PositionEvent> toEvent(JsonNode row) {
        try {
            return Optional.of(
                    new PositionEvent(
                            required(row, "trainNo"),
                            required(row, "statnId"),
                            required(row, "statnNm"),
                            TrainStatus.fromCode(required(row, "trainSttus")).orElseThrow(),
                            Direction.fromCode(required(row, "updnLine")).orElseThrow(),
                            required(row, "statnTid"),
                            required(row, "statnTnm"),
                            flag(row, "directAt"),
                            flag(row, "lstcarAt"),
                            AppTimeZone.parseKst(required(row, "recptnDt"))));
        } catch (NoSuchElementException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String required(JsonNode row, String field) {
        JsonNode value = row.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new NoSuchElementException(field);
        }
        return value.asString();
    }

    private static boolean flag(JsonNode row, String field) {
        return switch (required(row, field)) {
            case "1" -> true;
            case "0" -> false;
            default -> throw new IllegalArgumentException(field);
        };
    }
}
