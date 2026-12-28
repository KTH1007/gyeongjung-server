package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.Holidays;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcHolidays implements Holidays {

    private static final String COUNT_BY_DATE =
            "select count(*) from holiday where holiday_date = ?";

    private final JdbcTemplate jdbc;

    @Override
    public boolean contains(LocalDate date) {
        Integer count = jdbc.queryForObject(COUNT_BY_DATE, Integer.class, date);
        return count != null && count > 0;
    }
}
