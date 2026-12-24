package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.CollectPositionsUseCase;
import com.gyeongjung.shared.MySqlContainerSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcPositionEventStoreIT extends MySqlContainerSupport {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC);
    private static final String RECORDING = "replay/seoul-position-2026-11-10.jsonl";

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired RawPositionEventTestRepository events;
    @Autowired TransactionTemplate transactions;

    private final CyclicBarrier together = new CyclicBarrier(2);

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private JdbcPositionEventStore store;
    private CollectPositionsUseCase useCase;

    @BeforeEach
    void setUp() {
        store = new JdbcPositionEventStore(jdbcTemplate);
        useCase =
                new CollectPositionsUseCase(
                        new ReplayPositionSource(new ClassPathResource(RECORDING), CLOCK),
                        store,
                        new JdbcApiCallLedger(jdbcTemplate),
                        event -> {},
                        TransactionOperations.withoutTransaction(),
                        new CollectorMetrics(
                                new SimpleMeterRegistry(),
                                new JdbcApiCallLedger(jdbcTemplate),
                                CLOCK));
        logs.start();
        ((Logger) LoggerFactory.getLogger(JdbcPositionEventStore.class)).addAppender(logs);
    }

    // 저장소는 문장마다 커밋하므로 트랜잭션 롤백 대신 지운다.
    @AfterEach
    void clean() {
        ((Logger) LoggerFactory.getLogger(JdbcPositionEventStore.class)).detachAppender(logs);
        // delete로 비우면 지운 자리의 잠금 때문에 이어지는 동시 저장이 가끔 교착으로 실패한다.
        jdbcTemplate.execute("truncate table raw_position_event");
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void 녹화본_40개를_수집하면_396행이_저장된다() {
        // when
        int stored = collect(40);

        // then
        assertThat(stored).isEqualTo(396);
        assertThat(rowCount()).isEqualTo(396);
    }

    @Test
    void 같은_녹화본을_다시_수집하면_저장하지_않는다() {
        // given
        collect(40);

        // when
        int storedAgain = collect(40);

        // then
        assertThat(storedAgain).isZero();
        assertThat(rowCount()).isEqualTo(396);
    }

    @Test
    void 한_목록_안에_같은_위치가_두_번_있으면_한_번만_저장하고_실패하지_않는다() {
        // given
        PositionEvent event = firstSnapshot().getFirst();

        // when
        List<PositionEvent> saved = store.saveNewOnly(List.of(event, event), CLOCK.instant());

        // then
        // 미리 걸러 내는 조회에는 둘 다 없어서 두 번째 INSERT가 유니크 위반을 낸다. 그 줄만 건너뛰어야 한다.
        assertThat(saved).containsExactly(event);
        assertThat(rowCount()).isEqualTo(1);
        // 정상이면 미리 조회에서 다 걸러지므로, 이 경로는 수집이 겹쳤다는 신호라 남긴다.
        assertThat(logs.list).anyMatch(log -> log.getLevel() == Level.WARN);
    }

    @Test
    void 저장한_값을_엔티티로_다시_읽으면_같다() {
        // given
        PositionEvent event = firstSnapshot().getFirst();

        // when
        store.saveNewOnly(List.of(event), CLOCK.instant());

        // then
        RawPositionEventEntity row = events.findAll().getFirst();
        assertThat(row.getTrainNo()).isEqualTo(event.trainNo());
        assertThat(row.getStationId()).isEqualTo(event.stationId());
        assertThat(row.getTrainStatus()).isEqualTo(event.status());
        assertThat(row.getDirection()).isEqualTo(event.direction());
        assertThat(row.getReceivedAt()).isEqualTo(event.receivedAt());
        assertThat(row.getPolledAt()).isEqualTo(CLOCK.instant());
    }

    // 잠금을 잃은 worker가 받아 둔 응답을 마저 저장하는 동안 새 worker도 저장하는 상황이다.
    @Test
    void 두_수집이_같은_위치를_다른_순서로_동시에_저장해도_둘_다_성공하고_한_벌만_남는다() throws Exception {
        // given
        int rounds = 20;
        List<PositionEvent> snapshot = firstSnapshot();
        List<Callable<Integer>> collects =
                List.of(savingTogether(snapshot), savingTogether(snapshot.reversed()));

        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < rounds; round++) {
                clean();

                // when
                List<Future<Integer>> done = workers.invokeAll(collects);
                int stored = done.get(0).get() + done.get(1).get();

                // then
                assertThat(stored).isEqualTo(snapshot.size());
                assertThat(rowCount()).isEqualTo(snapshot.size());
            }
        }
    }

    // 넣는 순서는 교착을 피하려고 정한 것이라, 받는 쪽에는 시간 순서로 돌려준다.
    @Test
    void 저장한_위치를_받은_시각_순서로_돌려준다() {
        // given: 유니크 키 순서로는 나중 위치(역 ID가 더 작다)가 먼저다
        PositionEvent first = firstSnapshot().getFirst();
        PositionEvent earlier = at(first, "1063075320", first.receivedAt());
        PositionEvent later = at(first, "1063075319", first.receivedAt().plusSeconds(60));

        // when
        List<PositionEvent> saved = store.saveNewOnly(List.of(later, earlier), CLOCK.instant());

        // then
        assertThat(saved).containsExactly(earlier, later);
    }

    @Test
    void 빈_목록이면_아무것도_하지_않는다() {
        // when
        List<PositionEvent> saved = store.saveNewOnly(List.of(), CLOCK.instant());

        // then
        // 빈 목록으로 IN () 조회를 만들면 SQL 문법 오류가 난다.
        assertThat(saved).isEmpty();
    }

    private static PositionEvent at(PositionEvent event, String stationId, Instant receivedAt) {
        return new PositionEvent(
                event.trainNo(),
                stationId,
                event.stationName(),
                event.status(),
                event.direction(),
                event.destinationId(),
                event.destinationName(),
                event.express(),
                event.lastCar(),
                receivedAt);
    }

    private Callable<Integer> savingTogether(List<PositionEvent> snapshot) {
        return () -> {
            together.await();
            return transactions.execute(
                    status -> store.saveNewOnly(snapshot, CLOCK.instant()).size());
        };
    }

    private int collect(int times) {
        return IntStream.range(0, times).map(i -> useCase.collectOnce().stored()).sum();
    }

    private int rowCount() {
        return jdbcTemplate.queryForObject(
                "select count(*) from raw_position_event", Integer.class);
    }

    private static List<PositionEvent> firstSnapshot() {
        return new ReplayPositionSource(new ClassPathResource(RECORDING), CLOCK).fetch().events();
    }
}
