package com.gyeongjung.passage.infrastructure;

import com.gyeongjung.passage.Delay;
import com.gyeongjung.passage.TrainDelays;
import com.gyeongjung.schedule.ServiceCalendar;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@RequiredArgsConstructor
class JdbcTrainDelays implements TrainDelays {

    // 본 시각으로 고르면 앞 역의 도착이 다음 역의 진입보다 1초 늦게 올 때 앞 역이 마지막 역이 된다.
    private static final String LATEST =
            """
            select train_no, scheduled_at, entered_at, arrived_at
            from (
                select p.*, row_number() over (
                    partition by train_no
                    order by scheduled_at desc) as recency
                from passage p
                where service_date = :serviceDate
                    and train_no in (:trainNos)
                    and scheduled_at is not null) compared
            where recency = 1
            """;

    private final JdbcTemplate jdbc;
    private final ServiceCalendar calendar;
    private final Clock clock;

    @Override
    public Map<String, Delay> latest(Collection<String> trainNos) {
        Map<String, Delay> delays = new HashMap<>();
        // 빈 목록은 in ()이 되어 SQL 문법 오류가 난다.
        if (trainNos.isEmpty()) {
            return delays;
        }
        for (String trainNo : trainNos) {
            delays.put(trainNo, Delay.UNKNOWN);
        }
        LocalDate today = calendar.serviceDate(clock.instant());
        new NamedParameterJdbcTemplate(jdbc)
                .query(
                        LATEST,
                        Map.of("serviceDate", today, "trainNos", trainNos),
                        row -> {
                            delays.put(row.getString("train_no"), toDelay(row));
                        });
        return delays;
    }

    private static Delay toDelay(ResultSet row) throws SQLException {
        return Delay.of(
                instant(row, "scheduled_at"),
                instant(row, "entered_at"),
                instant(row, "arrived_at"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        LocalDateTime utc = row.getObject(column, LocalDateTime.class);
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
