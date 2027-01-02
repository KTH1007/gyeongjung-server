package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.Timetable;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.TrainStop;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

@RequiredArgsConstructor
class JdbcTimetable implements Timetable {

    private static final String FIND_STOPS =
            """
            select train_no, station_code, arrival_seconds, departure_seconds
            from timetable
            where kind = :kind and train_no in (:trainNos)
            """;

    private final JdbcTemplate jdbc;

    @Override
    public Map<TrainStop, ScheduledStop> findStops(
            TimetableKind kind, Collection<String> trainNos) {
        Map<TrainStop, ScheduledStop> stops = new HashMap<>();
        // 빈 목록은 in ()이 되어 SQL 문법 오류가 난다.
        if (trainNos.isEmpty()) {
            return stops;
        }
        new NamedParameterJdbcTemplate(jdbc)
                .query(
                        FIND_STOPS,
                        Map.of("kind", kind.name(), "trainNos", trainNos),
                        row -> {
                            stops.put(toTrainStop(row), toStop(row));
                        });
        return stops;
    }

    private static TrainStop toTrainStop(ResultSet row) throws SQLException {
        return new TrainStop(row.getString("train_no"), row.getString("station_code"));
    }

    // getInt는 NULL을 0으로 바꿔서 시발역의 도착이 0시로 읽힌다.
    private static ScheduledStop toStop(ResultSet row) throws SQLException {
        return new ScheduledStop(
                row.getObject("arrival_seconds", Integer.class),
                row.getObject("departure_seconds", Integer.class));
    }
}
