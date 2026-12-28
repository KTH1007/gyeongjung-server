package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.schedule.application.Holiday;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcHolidayStoreIT extends MySqlContainerSupport {

    private static final Instant NOW = Instant.parse("2026-12-28T03:00:00Z");
    private static final Instant NEXT_MONTH = Instant.parse("2027-01-28T03:00:00Z");
    private static final LocalDate NEW_YEAR = LocalDate.of(2027, 1, 1);
    private static final LocalDate MARCH_FIRST = LocalDate.of(2027, 3, 1);

    @Autowired JdbcTemplate jdbcTemplate;

    private JdbcHolidayStore store;

    @BeforeEach
    void setUp() {
        store = new JdbcHolidayStore(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from holiday");
    }

    @Test
    void 두_번_저장해도_결과가_같다() {
        // given
        List<Holiday> holidays =
                List.of(new Holiday(NEW_YEAR, "1월1일"), new Holiday(MARCH_FIRST, "삼일절"));
        store.saveAll(holidays, NOW);
        List<Map<String, Object>> first = rows();

        // when
        store.saveAll(holidays, NOW);

        // then
        assertThat(first).hasSize(2);
        assertThat(rows()).isEqualTo(first);
    }

    @Test
    void 이름이_바뀌면_고친다() {
        // given
        store.saveAll(List.of(new Holiday(NEW_YEAR, "신정")), NOW);

        // when
        store.saveAll(List.of(new Holiday(NEW_YEAR, "1월1일")), NEXT_MONTH);

        // then
        assertThat(nameOf(NEW_YEAR)).isEqualTo("1월1일");
    }

    @Test
    void 사람이_넣은_공휴일은_건드리지_않는다() {
        // given
        jdbcTemplate.update(
                "insert into holiday (holiday_date, name, manual, created_at, updated_at)"
                        + " values (?, '임시공휴일', true, '2026-12-01', '2026-12-01')",
                NEW_YEAR);
        List<Map<String, Object>> before = rows();

        // when
        store.saveAll(List.of(new Holiday(NEW_YEAR, "1월1일")), NOW);

        // then
        assertThat(rows()).isEqualTo(before);
    }

    private List<Map<String, Object>> rows() {
        return jdbcTemplate.queryForList("select * from holiday order by holiday_date");
    }

    private String nameOf(LocalDate date) {
        return jdbcTemplate.queryForObject(
                "select name from holiday where holiday_date = ?", String.class, date);
    }
}
