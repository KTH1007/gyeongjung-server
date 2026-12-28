package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcBatchHistoryIT extends MySqlContainerSupport {

    private static final Instant FIRST = Instant.parse("2026-12-28T03:00:00.123Z");
    private static final Instant NEXT_WEEK = Instant.parse("2027-01-04T03:00:00.456Z");

    @Autowired JdbcTemplate jdbcTemplate;

    private JdbcBatchHistory history;

    @BeforeEach
    void setUp() {
        history = new JdbcBatchHistory(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from schedule_batch");
    }

    @Test
    void 성공한_적이_없으면_비어_있다() {
        assertThat(history.lastSuccess("holiday")).isEmpty();
    }

    @Test
    void 마지막_성공_시각만_남긴다() {
        // given
        history.recordSuccess("holiday", FIRST);

        // when
        history.recordSuccess("holiday", NEXT_WEEK);

        // then
        assertThat(history.lastSuccess("holiday")).contains(NEXT_WEEK);
    }

    @Test
    void 배치마다_따로_기록한다() {
        // given
        history.recordSuccess("holiday", FIRST);

        // when
        history.recordSuccess("timetable", NEXT_WEEK);

        // then
        assertThat(history.lastSuccess("holiday")).contains(FIRST);
        assertThat(history.lastSuccess("timetable")).contains(NEXT_WEEK);
    }
}
