package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.collector.application.PollingWatchdog;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

// 폴링을 실제로 켜는 유일한 시험이다. 끝나면 컨텍스트를 닫아 잠금과 스레드가 다른 시험에 남지 않게 한다.
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "seoul.source=replay",
            "collector.polling.enabled=true"
        })
@DirtiesContext
class PollingWiringIT extends MySqlContainerSupport {

    // KST 2026-11-10 10:00 (90초 구간). 실제 시계면 시험 시각에 따라 운행 시간 밖이라 부르지 않는다.
    private static final Instant DAYTIME = Instant.parse("2026-11-10T01:00:00Z");

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PollingWatchdog watchdog;
    @Autowired RecordingNotifier alerts;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void worker가_재생_소스로_수집해_저장하고_장부에_센다() {
        // when & then
        await().atMost(Duration.ofSeconds(10))
                .until(() -> count("select count(*) from raw_position_event") > 0);
        assertThat(count("select calls from api_call_ledger where call_date = '2026-11-10'"))
                .isEqualTo(1);
        assertThat(count("select IS_USED_LOCK('gyeongjung-collector') is not null")).isEqualTo(1);
    }

    @Test
    void 차례가_끝나면_워치독에_박동을_남긴다() {
        // when & then
        // 첫 차례가 DAYTIME에 박동을 남겼다면, 6분 뒤 확인은 10:00:00부터 멈췄다고 본다.
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> {
                    watchdog.check(DAYTIME.plus(Duration.ofMinutes(6)));
                    assertThat(alerts.sent)
                            .extracting(OpsAlert::detail)
                            .contains("10:00:00부터 6분째 차례가 끝나지 않음");
                });
    }

    private long count(String sql) {
        return jdbcTemplate.queryForObject(sql, Long.class);
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(DAYTIME, ZoneOffset.UTC);
        }

        @Bean
        @Primary
        RecordingNotifier recordingNotifier() {
            return new RecordingNotifier();
        }
    }

    static class RecordingNotifier implements OpsNotifier {
        final List<OpsAlert> sent = new CopyOnWriteArrayList<>();

        @Override
        public void notify(OpsAlert alert) {
            sent.add(alert);
        }
    }
}
