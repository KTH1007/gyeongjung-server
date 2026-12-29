package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.TimetableRow;
import com.gyeongjung.schedule.application.port.out.TimetableStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcTimetableStore implements TimetableStore {

    // 있는 열차만 고치면 개편으로 없어진 열차가 계속 남아서 통째로 바꾼다.
    private static final String DELETE =
            "delete from timetable where kind = ? and station_code = ?";
    private static final String INSERT =
            """
            insert into timetable (
                kind, station_code, train_no, arrival_seconds, departure_seconds,
                created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbc;

    @Override
    public void replace(
            TimetableKind kind, String stationCode, List<TimetableRow> rows, Instant now) {
        LocalDateTime utcNow = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        List<Object[]> values = new ArrayList<>();
        for (TimetableRow row : rows) {
            ScheduledStop stop = row.stop();
            values.add(
                    new Object[] {
                        kind.name(),
                        stationCode,
                        row.trainNo(),
                        stop.arrivalSeconds(),
                        stop.departureSeconds(),
                        utcNow,
                        utcNow
                    });
        }
        jdbc.update(DELETE, kind.name(), stationCode);
        jdbc.batchUpdate(INSERT, values);
    }
}
