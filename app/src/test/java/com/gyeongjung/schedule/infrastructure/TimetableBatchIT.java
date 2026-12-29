package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.application.TimetableRow;
import com.gyeongjung.schedule.application.port.out.TimetableSource;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

// 배치를 실제로 켠다. 끝나면 컨텍스트를 닫아 스레드가 다른 시험에 남지 않게 한다.
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "timetable.batch.enabled=true",
            "timetable.batch.interval=0s",
            "KRIC_KEY=test-key"
        })
@DirtiesContext
class TimetableBatchIT extends MySqlContainerSupport {

    // 도라산을 뺀 57개 역의 평일표와 휴일표
    private static final int ALL_TABLES = 114;

    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from timetable");
        jdbcTemplate.update("delete from schedule_batch");
    }

    @Test
    void worker가_뜨면_바로_모든_역의_시간표를_받아_저장한다() {
        // when & then
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("select count(*) from schedule_batch") == ALL_TABLES);
        assertThat(count("select count(*) from timetable")).isEqualTo(ALL_TABLES);
    }

    private int count(String sql) {
        return jdbcTemplate.queryForObject(sql, Integer.class);
    }

    @TestConfiguration
    static class FakeSourceConfig {

        @Bean
        @Primary
        TimetableSource fakeTimetableSource() {
            return (kind, stationCode) ->
                    List.of(new TimetableRow("5001", new ScheduledStop(19_020, 19_050)));
        }
    }
}
