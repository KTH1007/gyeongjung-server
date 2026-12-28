package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.application.port.out.BatchHistory;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcBatchHistory implements BatchHistory {

    private static final String SELECT =
            "select last_success_at from schedule_batch where name = ?";
    private static final String UPSERT =
            """
            insert into schedule_batch (name, last_success_at, created_at, updated_at)
            values (?, ?, ?, ?) as finished
            on duplicate key update
                last_success_at = finished.last_success_at,
                updated_at = finished.updated_at
            """;

    private final JdbcTemplate jdbc;

    @Override
    public Optional<Instant> lastSuccess(String batch) {
        List<LocalDateTime> found = jdbc.queryForList(SELECT, LocalDateTime.class, batch);
        return found.stream().findFirst().map(utc -> utc.toInstant(ZoneOffset.UTC));
    }

    @Override
    public void recordSuccess(String batch, Instant at) {
        LocalDateTime utc = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update(UPSERT, batch, utc, utc, utc);
    }
}
