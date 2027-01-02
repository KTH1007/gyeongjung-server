package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.collector.PositionLog;
import com.gyeongjung.passage.application.RecordPassagesUseCase;
import com.gyeongjung.passage.application.ScheduledArrivals;
import com.gyeongjung.passage.application.port.out.PassageStore;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.Timetable;
import com.gyeongjung.shared.MySqlContainerSupport;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class RecordPassagesIT extends MySqlContainerSupport {

    // KST 2026-12-30 13:10:20
    private static final Instant ENTERED = Instant.parse("2026-12-30T04:10:20Z");
    private static final int ENTERING = 0;
    private static final int ARRIVED = 1;

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired PositionLog positionLog;
    @Autowired StationLine line;
    @Autowired ServiceCalendar calendar;
    @Autowired Timetable timetable;

    private JdbcPassageStore store;

    @BeforeEach
    void setUp() {
        store = new JdbcPassageStore(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from timetable");
        jdbcTemplate.update("delete from passage");
        jdbcTemplate.update("delete from passage_progress");
    }

    @Test
    void 통과를_저장한_뒤_죽으면_아무것도_남지_않고_다시_하면_이어서_한다() {
        // given
        save("5062", ENTERING, ENTERED);
        save("5062", ARRIVED, ENTERED.plusSeconds(55));
        PassageStore dying =
                new JdbcPassageStore(jdbcTemplate) {
                    @Override
                    public void advanceTo(long eventId, Instant now) {
                        throw new IllegalStateException("번호를 적기 직전에 죽음");
                    }
                };

        // when
        assertThatThrownBy(() -> useCase(dying).recordNew())
                .isInstanceOf(IllegalStateException.class);

        // then
        assertThat(passages()).isEmpty();
        assertThat(store.lastEventId()).isZero();
        useCase(store).recordNew();
        assertThat(passages()).containsExactly("5062 K123 04:10:20 04:11:15");
    }

    @Test
    void 신호가_몇_번_빠져도_다음에_모두_따라잡는다() {
        // given
        save("5062", ENTERING, ENTERED);
        useCase(store).recordNew();
        save("5062", ARRIVED, ENTERED.plusSeconds(55));
        save("5064", ENTERING, ENTERED.plusSeconds(600));

        // when
        useCase(store).recordNew();

        // then
        assertThat(passages())
                .containsExactly("5062 K123 04:10:20 04:11:15", "5064 K123 04:20:20 -");
    }

    @Test
    void 작은_번호가_더_늦게_저장돼도_빠뜨리지_않는다() {
        // given
        TransactionTemplate other = new TransactionTemplate(transactionManager);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.executeWithoutResult(slow -> {
            save("5062", ENTERING, ENTERED);
            other.executeWithoutResult(fast -> save("5064", ENTERING, ENTERED));
            other.executeWithoutResult(fast -> useCase(store).recordNew());
        });
        assertThat(passages()).containsExactly("5064 K123 04:10:20 -");

        // when
        useCase(store).recordNew();

        // then
        assertThat(passages()).containsExactly("5062 K123 04:10:20 -", "5064 K123 04:10:20 -");
    }

    @Test
    void 두_worker가_동시에_기록해도_한_번_한_것과_같다() throws Exception {
        // given
        for (int trainNo = 1000; trainNo < 2500; trainNo++) {
            save(String.valueOf(trainNo), ENTERING, ENTERED);
        }
        insertTimetable("1500", 47_400);
        insertTimetable("2400", 47_400);
        useCase(store).recordNew();
        List<String> expected = passages();
        List<String> scheduled = scheduledTrains();
        jdbcTemplate.update("delete from passage");
        jdbcTemplate.update("delete from passage_progress");

        // when
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<?> one = workers.submit(() -> recordTogether(start));
            Future<?> other = workers.submit(() -> recordTogether(start));
            one.get();
            other.get();
        }

        // then
        assertThat(passages()).hasSize(1_500).isEqualTo(expected);
        assertThat(scheduledTrains()).hasSize(2).isEqualTo(scheduled);
        assertThat(store.lastEventId()).isEqualTo(lastSavedId());
    }

    @Test
    void 시간표가_바뀐_뒤_처음부터_다시_기록해도_처음_예정_시각이_남는다() {
        // given
        // KST 13:10:00
        int scheduled = 47_400;
        insertTimetable("5062", scheduled);
        save("5062", ENTERING, ENTERED);
        useCase(store).recordNew();
        jdbcTemplate.update("update timetable set arrival_seconds = ?", scheduled + 600);
        jdbcTemplate.update("delete from passage_progress");

        // when
        useCase(store).recordNew();

        // then
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select scheduled_at from passage", LocalDateTime.class))
                .isEqualTo(LocalDateTime.of(2026, 12, 30, 4, 10));
    }

    private void insertTimetable(String trainNo, int arrivalSeconds) {
        jdbcTemplate.update(
                """
                insert into timetable (
                    kind, station_code, train_no, arrival_seconds, created_at, updated_at)
                values ('WEEKDAY', 'K123', ?, ?, utc_timestamp(3), utc_timestamp(3))
                """,
                trainNo,
                arrivalSeconds);
    }

    private Void recordTogether(CyclicBarrier start) throws Exception {
        start.await();
        useCase(store).recordNew();
        return null;
    }

    private RecordPassagesUseCase useCase(PassageStore target) {
        return new RecordPassagesUseCase(
                positionLog,
                line,
                calendar,
                new ScheduledArrivals(calendar, timetable),
                target,
                transactions,
                Clock.systemUTC());
    }

    private void save(String trainNo, int status, Instant receivedAt) {
        LocalDateTime utc = LocalDateTime.ofInstant(receivedAt, ZoneOffset.UTC);
        jdbcTemplate.update(
                """
                insert into raw_position_event (
                    train_no, station_id, station_name, train_status, direction, destination_id,
                    destination_name, express, last_car, received_at, polled_at)
                values (?, '1063075123', '구리', ?, 1, '1063075137', '용문', false, false, ?, ?)
                """,
                trainNo,
                status,
                utc,
                utc);
    }

    private long lastSavedId() {
        return jdbcTemplate.queryForObject("select max(id) from raw_position_event", Long.class);
    }

    private List<String> scheduledTrains() {
        return jdbcTemplate.queryForList(
                """
                select concat_ws(' ', train_no, scheduled_at)
                from passage where scheduled_at is not null order by train_no
                """,
                String.class);
    }

    private List<String> passages() {
        return jdbcTemplate.queryForList(
                """
                select concat_ws(' ', train_no, station_code,
                    coalesce(time_format(entered_at, '%H:%i:%s'), '-'),
                    coalesce(time_format(arrived_at, '%H:%i:%s'), '-'))
                from passage order by train_no
                """,
                String.class);
    }
}
