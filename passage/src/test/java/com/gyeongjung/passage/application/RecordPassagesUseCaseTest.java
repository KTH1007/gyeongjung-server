package com.gyeongjung.passage.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.LoggedPosition;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.passage.application.port.out.PassageStore;
import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.TrainStop;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

class RecordPassagesUseCaseTest {

    // KST 2026-12-30 13:10:20
    private static final Instant ENTERED = Instant.parse("2026-12-30T04:10:20Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final String GURI_SEOUL_ID = "1063075123";
    private static final StationLine LINE =
            new StationLine(List.of(new Station("K123", GURI_SEOUL_ID, "구리", 41, null, true)));

    private static final ServiceCalendar CALENDAR = new ServiceCalendar(date -> false);
    // 구리역 도착 예정 KST 13:10:00
    private static final Instant SCHEDULED = Instant.parse("2026-12-30T04:10:00Z");
    private static final Map<TrainStop, ScheduledStop> STOPS =
            Map.of(new TrainStop("5062", "K123"), new ScheduledStop(47_400, 47_430));

    private final List<LoggedPosition> log = new ArrayList<>();
    private final FakePassageStore store = new FakePassageStore();
    private final RecordPassagesUseCase useCase =
            new RecordPassagesUseCase(
                    this::readLog,
                    LINE,
                    CALENDAR,
                    new ScheduledArrivals(CALENDAR, (kind, trainNos) -> STOPS),
                    store,
                    TransactionOperations.withoutTransaction(),
                    Clock.fixed(ENTERED, ZoneOffset.UTC));

    @Test
    void 진입과_도착을_예정_시각과_함께_남긴다() {
        // given
        Instant arrived = ENTERED.plusSeconds(55);
        log.add(position(1, "5062", TrainStatus.ENTERING, ENTERED));
        log.add(position(2, "5062", TrainStatus.ARRIVED, arrived));

        // when
        useCase.recordNew();

        // then
        assertThat(store.merged)
                .containsExactly(
                        new Passage(DAY, "5062", "K123", SCHEDULED, ENTERED, null),
                        new Passage(DAY, "5062", "K123", SCHEDULED, null, arrived));
    }

    @Test
    void 자정을_넘긴_열차는_전날_운행일이다() {
        // given
        // KST 2026-12-31 00:30
        Instant afterMidnight = Instant.parse("2026-12-30T15:30:00Z");
        log.add(position(1, "5153", TrainStatus.ENTERING, afterMidnight));

        // when
        useCase.recordNew();

        // then
        assertThat(store.merged).extracting(Passage::serviceDate).containsExactly(DAY);
    }

    @Test
    void 역_표에_없는_역은_건너뛰고_나머지를_기록한다() {
        // given
        log.add(position(1, "5062", "9999999999", TrainStatus.ENTERING, ENTERED));
        log.add(position(2, "5064", TrainStatus.ENTERING, ENTERED));

        // when
        useCase.recordNew();

        // then
        assertThat(store.merged).extracting(Passage::trainNo).containsExactly("5064");
        assertThat(store.lastEventId()).isEqualTo(2);
    }

    @Test
    void 한_번에_읽는_양보다_많이_밀려_있어도_끝까지_기록한다() {
        // given
        for (int id = 1; id <= 2_500; id++) {
            log.add(position(id, String.valueOf(id), TrainStatus.ENTERING, ENTERED));
        }

        // when
        useCase.recordNew();

        // then
        assertThat(store.merged).extracting(Passage::trainNo).contains("1", "1000", "1001", "2500");
        assertThat(store.merged)
                .extracting(Passage::trainNo)
                .doesNotHaveDuplicates()
                .hasSize(2_500);
        assertThat(store.lastEventId()).isEqualTo(2_500);
    }

    @Test
    void 서버가_꺼지는_중이면_하던_쪽만_마치고_멈춘다() {
        // given
        for (int id = 1; id <= 2_500; id++) {
            log.add(position(id, String.valueOf(id), TrainStatus.ENTERING, ENTERED));
        }
        store.onMerge = () -> Thread.currentThread().interrupt();

        // when
        useCase.recordNew();

        // then
        assertThat(Thread.interrupted()).isTrue();
        assertThat(store.lastEventId()).isEqualTo(1_000);
    }

    @Test
    void 기록할_위치가_없으면_아무것도_저장하지_않는다() {
        // when
        useCase.recordNew();

        // then
        assertThat(store.merged).isEmpty();
        assertThat(store.lastEventId()).isZero();
    }

    private List<LoggedPosition> readLog(long afterId, int limit) {
        return log.stream().filter(position -> position.id() > afterId).limit(limit).toList();
    }

    private static LoggedPosition position(
            long id, String trainNo, TrainStatus status, Instant receivedAt) {
        return position(id, trainNo, GURI_SEOUL_ID, status, receivedAt);
    }

    private static LoggedPosition position(
            long id, String trainNo, String stationId, TrainStatus status, Instant receivedAt) {
        return new LoggedPosition(
                id,
                new PositionEvent(
                        trainNo,
                        stationId,
                        "구리",
                        status,
                        Direction.TOWARD_YONGMUN,
                        "1063075137",
                        "용문",
                        false,
                        false,
                        receivedAt));
    }

    // 합치는 규칙은 실제 DB 시험(JdbcPassageStoreIT)이 확인하므로, 여기서는 무엇을 넘겼는지만 모은다.
    private static class FakePassageStore implements PassageStore {

        private final List<Passage> merged = new ArrayList<>();
        private Runnable onMerge = () -> {};
        private long lastEventId;

        @Override
        public void merge(List<Passage> passages, Instant now) {
            onMerge.run();
            for (Passage passage : passages) {
                if (!merged.contains(passage)) {
                    merged.add(passage);
                }
            }
        }

        @Override
        public long lastEventId() {
            return lastEventId;
        }

        @Override
        public void advanceTo(long eventId, Instant now) {
            lastEventId = Math.max(lastEventId, eventId);
        }
    }
}
