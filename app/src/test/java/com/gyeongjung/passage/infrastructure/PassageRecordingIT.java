package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionOperations;

// 컨텍스트가 남아 있으면 다른 시험이 저장한 위치까지 뒤에서 기록해서, 끝나면 닫는다.
@DirtiesContext
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "passage.recording.enabled=true"
        })
class PassageRecordingIT extends MySqlContainerSupport {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;
    @Autowired ApplicationEventPublisher events;
    @Autowired List<OpsAlert> alerts;

    @AfterEach
    void clean() {
        await().until(() -> count("event_publication") == 0);
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from passage");
        jdbcTemplate.update("delete from passage_progress");
    }

    @Test
    void 위치가_저장되면_통과로_기록하고_발행_기록은_남기지_않는다() {
        // when
        collect("5062");

        // then
        await().until(() -> count("passage") == 1);
        assertThat(count("event_publication")).isZero();
    }

    @Test
    void 기록이_실패해도_수집은_저장되고_다음_신호에_밀린_것까지_기록한다() {
        // given
        jdbcTemplate.execute(
                "alter table passage add constraint reject_passage check (train_no = '')");
        try {
            collect("5062");
            await().until(() -> alertTitles().contains("통과 기록 실패"));
        } finally {
            jdbcTemplate.execute("alter table passage drop constraint reject_passage");
        }
        assertThat(count("passage")).isZero();
        assertThat(count("raw_position_event")).isEqualTo(1);
        assertThat(count("event_publication")).isZero();

        // when
        collect("5064");

        // then
        await().until(() -> count("passage") == 2);
    }

    // 수집과 같은 모양이다. 저장한 트랜잭션 안에서 이벤트를 발행한다.
    private void collect(String trainNo) {
        transactions.executeWithoutResult(status -> {
            jdbcTemplate.update(
                    """
                    insert into raw_position_event (
                        train_no, station_id, station_name, train_status, direction,
                        destination_id, destination_name, express, last_car, received_at,
                        polled_at)
                    values (?, '1063075123', '구리', 0, 1, '1063075137', '용문', false, false,
                        '2026-12-30 04:10:20', '2026-12-30 04:11:00')
                    """,
                    trainNo);
            events.publishEvent(new PositionCollected(Instant.now(), List.of()));
        });
    }

    private List<String> alertTitles() {
        return alerts.stream().map(OpsAlert::title).toList();
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("select count(*) from " + table, Integer.class);
    }

    @TestConfiguration
    static class AlertConfig {

        @Bean
        List<OpsAlert> alerts() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        @Primary
        OpsNotifier recordingNotifier(List<OpsAlert> alerts) {
            return alerts::add;
        }
    }
}
