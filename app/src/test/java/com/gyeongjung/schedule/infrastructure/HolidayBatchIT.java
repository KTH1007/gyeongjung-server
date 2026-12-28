package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.schedule.application.Holiday;
import com.gyeongjung.schedule.application.port.out.HolidaySource;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

// 배치를 실제로 켜는 유일한 시험이다. 끝나면 컨텍스트를 닫아 스레드가 다른 시험에 남지 않게 한다.
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "holiday.batch.enabled=true",
            "HOLIDAY_KEY=test-key"
        })
@DirtiesContext
class HolidayBatchIT extends MySqlContainerSupport {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired Set<String> batchThreads;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from holiday");
        jdbcTemplate.update("delete from schedule_batch");
    }

    @Test
    void worker가_뜨면_바로_공휴일을_받아_저장한다() {
        // when & then
        await().atMost(Duration.ofSeconds(10))
                .until(() -> count("select count(*) from schedule_batch") == 1);
        assertThat(count("select count(*) from holiday")).isEqualTo(12);
        // 폴링 스레드에서 돌면 특일 API가 느릴 때 수집이 밀린다.
        assertThat(batchThreads).hasSize(1).allMatch(name -> name.startsWith("scheduling-"));
    }

    private int count(String sql) {
        return jdbcTemplate.queryForObject(sql, Integer.class);
    }

    @TestConfiguration
    static class FakeSourceConfig {

        @Bean
        Set<String> batchThreads() {
            return ConcurrentHashMap.newKeySet();
        }

        @Bean
        @Primary
        HolidaySource fakeHolidaySource(Set<String> batchThreads) {
            return month -> {
                batchThreads.add(Thread.currentThread().getName());
                return List.of(new Holiday(month.atDay(1), "공휴일"));
            };
        }
    }
}
