package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.LoggedPosition;
import com.gyeongjung.collector.PositionLog;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcPositionLog implements PositionLog {

    private static final String AFTER =
            "select * from raw_position_event where id > ? order by id limit ?";

    private final JdbcTemplate jdbc;

    @Override
    public List<LoggedPosition> after(long afterId, int limit) {
        return jdbc.query(
                AFTER,
                (row, rowNum) ->
                        new LoggedPosition(row.getLong("id"), JdbcRecentPositions.toEvent(row)),
                afterId,
                limit);
    }
}
