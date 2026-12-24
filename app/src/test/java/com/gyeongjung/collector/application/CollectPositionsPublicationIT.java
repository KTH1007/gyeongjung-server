package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.collector.infrastructure.CollectorMetrics;
import com.gyeongjung.collector.infrastructure.JdbcApiCallLedger;
import com.gyeongjung.collector.infrastructure.JdbcPositionEventStore;
import com.gyeongjung.collector.infrastructure.ReplayPositionSource;
import com.gyeongjung.shared.MySqlContainerSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class CollectPositionsPublicationIT extends MySqlContainerSupport {

    @Autowired CollectPositionsUseCase useCase;
    @Autowired RecordingListener listener;
    @Autowired FixedSnapshotSource source;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        // 리스너는 비동기라, 기다리지 않은 시험의 호출이 다음 시험에 섞이지 않게 끝날 때까지 기다린다.
        await().until(() -> inFlightPublicationCount() == 0);
        listener.reset();
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from event_publication");
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void 새_위치를_저장하면_커밋_뒤에_리스너가_받는다() {
        // when
        useCase.collectOnce();

        // then
        await().until(() -> listener.received().size() == 1);
        assertThat(listener.received().getFirst().newEvents()).hasSize(26);
    }

    @Test
    void 새_위치가_없으면_발행하지_않는다() {
        // given
        useCase.collectOnce();
        await().until(() -> listener.received().size() == 1);

        // when
        useCase.collectOnce();

        // then
        await().during(Duration.ofMillis(500)).until(() -> listener.received().size() == 1);
    }

    @Test
    void 리스너가_성공하면_발행_기록을_지운다() {
        // when
        useCase.collectOnce();

        // then
        await().until(() -> listener.received().size() == 1 && publicationCount() == 0);
    }

    @Test
    void 리스너가_실패하면_다시_보낼_수_있게_발행_기록이_남고_저장은_유지된다() {
        // given
        listener.failNext();

        // when
        useCase.collectOnce();

        // then
        await().until(() -> listener.received().size() == 1 && failedPublicationCount() == 1);
        assertThat(rawRowCount()).isEqualTo(26);
    }

    @Test
    void 서울_API를_부르는_동안에는_트랜잭션을_열지_않는다() {
        // when
        useCase.collectOnce();

        // then
        // 외부 호출 중에 DB 연결을 쥐고 있으면 worker의 풀(5개)을 낭비한다.
        assertThat(source.transactionActiveDuringFetch()).isFalse();
    }

    @Test
    void 성공_시각을_남기지_못하면_저장과_발행도_되돌린다() {
        // given
        jdbcTemplate.execute(
                "alter table api_call_ledger add constraint reject_success"
                        + " check (last_success_at is null)");

        // when
        try {
            assertThatThrownBy(useCase::collectOnce).isInstanceOf(DataAccessException.class);
        } finally {
            jdbcTemplate.execute("alter table api_call_ledger drop constraint reject_success");
        }

        // then
        assertThat(rawRowCount()).isZero();
        assertThat(publicationCount()).isZero();
    }

    private int publicationCount() {
        return jdbcTemplate.queryForObject("select count(*) from event_publication", Integer.class);
    }

    // 성공한 기록은 지워지고(delete 모드) 실패한 기록은 FAILED로 남으므로, 그 밖의 미완료 행이 아직 도는 리스너다.
    private int inFlightPublicationCount() {
        return jdbcTemplate.queryForObject(
                "select count(*) from event_publication where completion_date is null and status <> 'FAILED'",
                Integer.class);
    }

    // 발행할 때 이미 미완료 행이 생기므로, 리스너가 실제로 실패해 FAILED로 바뀐 것까지 기다린다.
    private int failedPublicationCount() {
        return jdbcTemplate.queryForObject(
                "select count(*) from event_publication where completion_date is null and status = 'FAILED'",
                Integer.class);
    }

    private int rawRowCount() {
        return jdbcTemplate.queryForObject(
                "select count(*) from raw_position_event", Integer.class);
    }

    @TestConfiguration
    static class Config {

        @Bean
        FixedSnapshotSource fixedSnapshotSource() {
            return new FixedSnapshotSource();
        }

        @Bean
        CollectPositionsUseCase collectPositionsUseCase(
                FixedSnapshotSource source,
                JdbcTemplate jdbc,
                ApplicationEventPublisher events,
                TransactionOperations transactions) {
            return new CollectPositionsUseCase(
                    source,
                    new JdbcPositionEventStore(jdbc),
                    new JdbcApiCallLedger(jdbc),
                    events,
                    transactions,
                    new CollectorMetrics(
                            new SimpleMeterRegistry(),
                            new JdbcApiCallLedger(jdbc),
                            Clock.systemUTC()));
        }

        @Bean
        RecordingListener recordingListener() {
            return new RecordingListener();
        }
    }

    // 녹화본 첫 스냅샷(26개)을 매번 주고, 받아 오는 동안 트랜잭션이 열려 있었는지 남긴다.
    static class FixedSnapshotSource implements PositionSource {

        private static final Clock CLOCK =
                Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC);
        private final List<PositionEvent> events =
                new ReplayPositionSource(
                                new ClassPathResource("replay/seoul-position-2026-11-10.jsonl"),
                                CLOCK)
                        .fetch()
                        .events();
        private final AtomicBoolean transactionActive = new AtomicBoolean();

        @Override
        public PositionSnapshot fetch() {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                transactionActive.set(true);
            }
            return new PositionSnapshot(CLOCK.instant(), events, 0);
        }

        boolean transactionActiveDuringFetch() {
            return transactionActive.get();
        }
    }

    static class RecordingListener {

        private final List<PositionCollected> received = new CopyOnWriteArrayList<>();
        private final AtomicBoolean failNext = new AtomicBoolean();

        @ApplicationModuleListener
        void on(PositionCollected event) {
            received.add(event);
            if (failNext.compareAndSet(true, false)) {
                throw new IllegalStateException("시험용 리스너 실패");
            }
        }

        List<PositionCollected> received() {
            return received;
        }

        void failNext() {
            failNext.set(true);
        }

        void reset() {
            received.clear();
            failNext.set(false);
        }
    }
}
