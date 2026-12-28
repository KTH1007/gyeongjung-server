package com.gyeongjung.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class ServiceCalendarIT extends MySqlContainerSupport {

    private static final LocalDate CHRISTMAS_FRIDAY = LocalDate.of(2026, 12, 25);

    @Autowired ServiceCalendar calendar;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from holiday");
    }

    @Test
    void 공휴일_테이블에_있는_평일은_휴일표를_쓴다() {
        // given
        jdbcTemplate.update(
                "insert into holiday (holiday_date, name, manual, created_at, updated_at)"
                        + " values (?, '기독탄신일', false, utc_timestamp(3), utc_timestamp(3))",
                CHRISTMAS_FRIDAY);

        // when
        TimetableKind kind = calendar.kindOf(CHRISTMAS_FRIDAY);

        // then
        assertThat(kind).isEqualTo(TimetableKind.HOLIDAY);
    }

    @Test
    void 공휴일_테이블에_없는_평일은_평일표를_쓴다() {
        assertThat(calendar.kindOf(CHRISTMAS_FRIDAY)).isEqualTo(TimetableKind.WEEKDAY);
    }
}
