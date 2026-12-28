package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.application.Holiday;
import com.gyeongjung.schedule.application.port.out.HolidayStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcHolidayStore implements HolidayStore {

    // 조회하고 저장하면 그 사이에 사람이 넣은 행을 덮을 수 있어 한 문장으로 한다.
    private static final String UPSERT =
            """
            insert into holiday (holiday_date, name, manual, created_at, updated_at)
            values (?, ?, false, ?, ?) as fetched
            on duplicate key update
                name = if(holiday.manual, holiday.name, fetched.name),
                updated_at = if(holiday.manual, holiday.updated_at, fetched.updated_at)
            """;

    private final JdbcTemplate jdbc;

    @Override
    public void saveAll(List<Holiday> holidays, Instant now) {
        LocalDateTime utcNow = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        for (Holiday holiday : holidays) {
            jdbc.update(UPSERT, holiday.date(), holiday.name(), utcNow, utcNow);
        }
    }
}
