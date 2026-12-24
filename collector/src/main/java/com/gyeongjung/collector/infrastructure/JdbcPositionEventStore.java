package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionEventStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

// JPA로 저장하면 중복 위반 한 번에 세션이 깨져 수집 전체가 실패해서, JDBC로 한 줄씩 넣고 중복 위반만 건너뛴다.
@Slf4j
@RequiredArgsConstructor
public class JdbcPositionEventStore implements PositionEventStore {

    private static final String INSERT =
            "insert into raw_position_event (train_no, station_id, station_name, train_status,"
                    + " direction, destination_id, destination_name, express, last_car, received_at,"
                    + " polled_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    // 두 수집이 겹쳤을 때 서로 다른 순서로 넣으면 교착으로 한쪽이 실패해서, 늘 유니크 키 순서로 넣는다.
    private static final Comparator<PositionEvent> INSERT_ORDER =
            Comparator.comparing(PositionEvent::trainNo)
                    .thenComparing(PositionEvent::stationId)
                    .thenComparing(PositionEvent::status)
                    .thenComparing(PositionEvent::receivedAt);

    private final JdbcTemplate jdbc;

    @Override
    public List<PositionEvent> saveNewOnly(List<PositionEvent> events, Instant polledAt) {
        if (events.isEmpty()) {
            return List.of();
        }
        Set<Key> existing = existingKeys(events);
        List<PositionEvent> saved = new ArrayList<>();
        int overlapped = 0;
        for (PositionEvent event : events.stream().sorted(INSERT_ORDER).toList()) {
            if (existing.contains(Key.of(event))) {
                continue;
            }
            if (insert(event, polledAt)) {
                saved.add(event);
            } else {
                overlapped++;
            }
        }
        if (overlapped > 0) {
            // 정상이면 위 조회에서 다 걸러진다. 여기 오면 다른 수집과 겹쳤거나(잠금 #9를 의심) 한 응답에 같은 위치가 두 번 온 것이다.
            log.warn("이미 저장된 위치 {}개를 건너뛰었다 (다른 수집과 겹쳤거나 한 응답에 같은 위치가 두 번 옴)", overlapped);
        }
        saved.sort(Comparator.comparing(PositionEvent::receivedAt));
        return saved;
    }

    // 키 네 칸을 한 번에 정확히 묻기는 복잡해서, 인덱스 첫 칸(열차)과 수신 시각 범위로 넉넉히 가져와 자바에서 맞춘다.
    private Set<Key> existingKeys(List<PositionEvent> events) {
        List<String> trainNos = events.stream().map(PositionEvent::trainNo).distinct().toList();
        List<Instant> times = events.stream().map(PositionEvent::receivedAt).toList();
        String sql =
                "select train_no, station_id, train_status, received_at from raw_position_event"
                        + " where train_no in ("
                        + String.join(", ", Collections.nCopies(trainNos.size(), "?"))
                        + ") and received_at between ? and ?";
        List<Object> args = new ArrayList<>(trainNos);
        args.add(utc(Collections.min(times, Comparator.naturalOrder())));
        args.add(utc(Collections.max(times, Comparator.naturalOrder())));
        return new HashSet<>(
                jdbc.query(
                        sql,
                        (row, rowNum) ->
                                new Key(
                                        row.getString("train_no"),
                                        row.getString("station_id"),
                                        row.getString("train_status"),
                                        row.getObject("received_at", LocalDateTime.class)
                                                .toInstant(ZoneOffset.UTC)),
                        args.toArray()));
    }

    // 길이 초과 같은 다른 오류까지 삼키면 위치가 조용히 빠지므로, 중복 위반만 건너뛴다.
    private boolean insert(PositionEvent event, Instant polledAt) {
        try {
            jdbc.update(
                    INSERT,
                    event.trainNo(),
                    event.stationId(),
                    event.stationName(),
                    Integer.valueOf(event.status().code()),
                    Integer.valueOf(event.direction().code()),
                    event.destinationId(),
                    event.destinationName(),
                    event.express(),
                    event.lastCar(),
                    utc(event.receivedAt()),
                    utc(polledAt));
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    // 연결의 시간대 설정에 따라 값이 밀리지 않게 UTC 기준 날짜와 시각으로 넘긴다(JPA는 hibernate.jdbc.time_zone).
    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record Key(String trainNo, String stationId, String statusCode, Instant receivedAt) {

        static Key of(PositionEvent event) {
            return new Key(
                    event.trainNo(), event.stationId(), event.status().code(), event.receivedAt());
        }
    }
}
