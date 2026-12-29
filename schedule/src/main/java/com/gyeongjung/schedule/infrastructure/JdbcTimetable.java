package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.Timetable;
import com.gyeongjung.schedule.TimetableKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcTimetable implements Timetable {

    private static final String FIND =
            """
            select arrival_seconds, departure_seconds
            from timetable
            where kind = ? and station_code = ? and train_no = ?
            """;

    private final JdbcTemplate jdbc;

    @Override
    public Optional<ScheduledStop> find(TimetableKind kind, String trainNo, String stationCode) {
        List<ScheduledStop> stops =
                jdbc.query(FIND, (row, rowNum) -> toStop(row), kind.name(), stationCode, trainNo);
        return stops.stream().findFirst();
    }

    // getInt는 NULL을 0으로 바꿔서 시발역의 도착이 0시로 읽힌다.
    private static ScheduledStop toStop(ResultSet row) throws SQLException {
        return new ScheduledStop(
                row.getObject("arrival_seconds", Integer.class),
                row.getObject("departure_seconds", Integer.class));
    }
}
