package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.RecentPositions;
import com.gyeongjung.collector.TrainStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcRecentPositions implements RecentPositions {

    // 진입(0)과 도착(1)의 시각이 같으면 나중 일인 도착을 고른다.
    static final String LATEST_PER_TRAIN =
            "select * from (select e.*, row_number() over (partition by train_no"
                    + " order by received_at desc, train_status desc) as recency"
                    + " from raw_position_event e where polled_at >= ?) recent"
                    + " where recency = 1";

    private final JdbcTemplate jdbc;

    @Override
    public List<PositionEvent> latestPerTrain(Instant since) {
        return jdbc.query(
                LATEST_PER_TRAIN,
                (row, rowNum) -> toEvent(row),
                LocalDateTime.ofInstant(since, ZoneOffset.UTC));
    }

    @Override
    public Optional<Instant> lastCollectedAt() {
        LocalDateTime last =
                jdbc.queryForObject(
                        "select max(last_success_at) from api_call_ledger", LocalDateTime.class);
        return Optional.ofNullable(last).map(at -> at.toInstant(ZoneOffset.UTC));
    }

    private static PositionEvent toEvent(ResultSet row) throws SQLException {
        return new PositionEvent(
                row.getString("train_no"),
                row.getString("station_id"),
                row.getString("station_name"),
                TrainStatus.fromCode(row.getString("train_status")).orElseThrow(),
                Direction.fromCode(row.getString("direction")).orElseThrow(),
                row.getString("destination_id"),
                row.getString("destination_name"),
                row.getBoolean("express"),
                row.getBoolean("last_car"),
                row.getObject("received_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
    }
}
