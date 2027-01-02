package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.passage.application.Passage;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcPassageStoreIT extends MySqlContainerSupport {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final Instant ENTERED = Instant.parse("2026-12-30T04:10:20Z");
    private static final Instant ARRIVED = Instant.parse("2026-12-30T04:11:15Z");
    private static final Instant NOW = Instant.parse("2026-12-30T04:12:00Z");
    private static final String GURI = "K123";

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;

    private JdbcPassageStore store;

    @BeforeEach
    void setUp() {
        store = new JdbcPassageStore(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from passage");
        jdbcTemplate.update("delete from passage_progress");
    }

    @Test
    void 따로_온_진입과_도착을_한_통과로_합친다() {
        // given
        store.merge(List.of(entered(ENTERED)), NOW);

        // when
        store.merge(List.of(arrived(ARRIVED)), NOW.plusSeconds(90));

        // then
        assertThat(saved()).containsExactly(passage("5062", GURI, ENTERED, ARRIVED));
    }

    @Test
    void 같은_위치를_다시_합쳐도_결과가_같다() {
        // given
        List<Passage> passages = List.of(entered(ENTERED), arrived(ARRIVED));
        store.merge(passages, NOW);

        // when
        store.merge(passages, NOW.plusSeconds(90));

        // then
        assertThat(saved()).containsExactly(passage("5062", GURI, ENTERED, ARRIVED));
    }

    @Test
    void 온_순서와_상관없이_가장_이른_시각을_남긴다() {
        // given
        store.merge(List.of(arrived(ARRIVED), entered(ENTERED)), NOW);

        // when
        store.merge(
                List.of(
                        entered(ENTERED.minusSeconds(30)),
                        entered(ENTERED.plusSeconds(30)),
                        arrived(ARRIVED.plusSeconds(30)),
                        arrived(ARRIVED.minusSeconds(30))),
                NOW);

        // then
        assertThat(saved())
                .containsExactly(
                        passage("5062", GURI, ENTERED.minusSeconds(30), ARRIVED.minusSeconds(30)));
    }

    @Test
    void 예정_시각은_처음_기록한_것을_남긴다() {
        // given
        Instant scheduled = ENTERED.minusSeconds(20);
        store.merge(List.of(enteredWhenScheduledAt(scheduled)), NOW);

        // when
        store.merge(List.of(enteredWhenScheduledAt(scheduled.plusSeconds(600))), NOW);
        store.merge(List.of(enteredWhenScheduledAt(null)), NOW);

        // then
        assertThat(saved()).containsExactly(enteredWhenScheduledAt(scheduled));
    }

    @Test
    void 예정_시각_없이_기록한_통과는_나중에_채운다() {
        // given
        store.merge(List.of(enteredWhenScheduledAt(null)), NOW);

        // when
        store.merge(List.of(enteredWhenScheduledAt(ENTERED)), NOW);

        // then
        assertThat(saved()).containsExactly(enteredWhenScheduledAt(ENTERED));
    }

    @Test
    void 운행일이나_열차나_역이_다르면_따로_남긴다() {
        // given
        Passage base = entered(ENTERED);
        Passage nextDay = new Passage(DAY.plusDays(1), "5062", GURI, null, ENTERED, null);
        Passage otherTrain = passage("5064", GURI, ENTERED, null);
        Passage otherStation = passage("5062", "K124", ENTERED, null);

        // when
        store.merge(List.of(base, nextDay, otherTrain, otherStation), NOW);

        // then
        assertThat(saved()).containsExactlyInAnyOrder(base, nextDay, otherTrain, otherStation);
    }

    @Test
    void 옮긴_적이_없으면_번호가_0이다() {
        // when & then
        assertThat(store.lastEventId()).isZero();
    }

    @Test
    void 번호는_앞으로만_간다() {
        // given
        store.advanceTo(500, NOW);

        // when
        store.advanceTo(300, NOW.plusSeconds(90));

        // then
        assertThat(store.lastEventId()).isEqualTo(500);
        store.advanceTo(700, NOW.plusSeconds(180));
        assertThat(store.lastEventId()).isEqualTo(700);
    }

    @Test
    void 도중에_실패하면_통과와_번호가_둘_다_남지_않는다() {
        // when
        assertThatThrownBy(() ->
                        transactions.executeWithoutResult(status -> {
                            store.merge(List.of(entered(ENTERED)), NOW);
                            store.advanceTo(500, NOW);
                            throw new IllegalStateException("저장 직후 죽음");
                        }))
                .isInstanceOf(IllegalStateException.class);

        // then
        assertThat(saved()).isEmpty();
        assertThat(store.lastEventId()).isZero();
    }

    @Test
    void 두_worker가_같은_통과를_반대_순서로_저장해도_교착이_없다() throws Exception {
        // given
        List<Passage> passages = new ArrayList<>();
        for (int trainNo = 5000; trainNo < 5100; trainNo++) {
            passages.add(passage(String.valueOf(trainNo), GURI, ENTERED, null));
        }

        // when
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 20; round++) {
                jdbcTemplate.update("delete from passage");
                CyclicBarrier start = new CyclicBarrier(2);
                Future<?> one = workers.submit(() -> mergeTogether(start, passages));
                Future<?> other = workers.submit(() -> mergeTogether(start, passages.reversed()));
                one.get();
                other.get();
            }
        }

        // then
        assertThat(saved()).containsExactlyInAnyOrderElementsOf(passages);
    }

    private Void mergeTogether(CyclicBarrier start, List<Passage> passages) throws Exception {
        start.await();
        transactions.executeWithoutResult(status -> store.merge(passages, NOW));
        return null;
    }

    private static Passage enteredWhenScheduledAt(Instant scheduledAt) {
        return new Passage(DAY, "5062", GURI, scheduledAt, ENTERED, null);
    }

    private static Passage entered(Instant at) {
        return passage("5062", GURI, at, null);
    }

    private static Passage arrived(Instant at) {
        return passage("5062", GURI, null, at);
    }

    private static Passage passage(
            String trainNo, String stationCode, Instant enteredAt, Instant arrivedAt) {
        return new Passage(DAY, trainNo, stationCode, null, enteredAt, arrivedAt);
    }

    private List<Passage> saved() {
        return jdbcTemplate.query(
                "select * from passage",
                (row, rowNum) ->
                        new Passage(
                                row.getObject("service_date", LocalDate.class),
                                row.getString("train_no"),
                                row.getString("station_code"),
                                instant(row.getObject("scheduled_at", LocalDateTime.class)),
                                instant(row.getObject("entered_at", LocalDateTime.class)),
                                instant(row.getObject("arrived_at", LocalDateTime.class))));
    }

    private static Instant instant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
}
