package com.gyeongjung.schedule.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.schedule.application.port.out.TimetableSource;
import com.gyeongjung.shared.MutableClock;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

class RefreshTimetableUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final StationLine LINE =
            new StationLine(
                    List.of(
                            station("K338", null, "도라산"),
                            station("K335", "1063075335", "문산"),
                            station("K123", "1063075123", "구리")));
    private static final List<TimetableRow> ROWS =
            List.of(new TimetableRow("5001", new ScheduledStop(19_020, 19_050)));

    private final MutableClock clock = new MutableClock(NOW);
    private final List<String> requested = new ArrayList<>();
    private final List<String> saved = new ArrayList<>();
    private final FakeHistory history = new FakeHistory();
    private final List<OpsAlert> alerts = new ArrayList<>();

    @Test
    void 처음이면_실시간_위치가_나오는_역의_평일표와_휴일표를_받아_저장한다() {
        // when
        useCase().refreshIfDue();

        // then
        assertThat(saved)
                .containsExactly("WEEKDAY K335", "HOLIDAY K335", "WEEKDAY K123", "HOLIDAY K123");
        assertThat(alerts).isEmpty();
    }

    @Test
    void 받은_지_30일이_지난_표만_다시_받는다() {
        // given
        useCase().refreshIfDue();
        Instant almostDue = NOW.minus(Duration.ofDays(30)).plusSeconds(1);
        Instant due = NOW.minus(Duration.ofDays(30));
        history.recordSuccess("timetable:WEEKDAY:K335", almostDue);
        history.recordSuccess("timetable:HOLIDAY:K123", due);
        saved.clear();

        // when
        useCase().refreshIfDue();

        // then
        assertThat(saved).containsExactly("HOLIDAY K123");
    }

    @Test
    void 받지_못한_표만_빼고_나머지는_저장하고_한_번만_알린다() {
        // when
        failingAt("K335").refreshIfDue();

        // then
        assertThat(saved).containsExactly("WEEKDAY K123", "HOLIDAY K123");
        assertThat(alerts).hasSize(1);
        assertThat(alerts.getFirst().title()).contains("2건");
        assertThat(alerts.getFirst().detail()).contains("응답 없음");
    }

    @Test
    void 다음_확인_때_받지_못한_표만_다시_받는다() {
        // given
        failingAt("K335").refreshIfDue();
        requested.clear();

        // when
        useCase().refreshIfDue();

        // then
        assertThat(requested).containsExactly("WEEKDAY K335", "HOLIDAY K335");
    }

    @Test
    void 서버가_꺼지는_중이면_남은_역을_부르지_않고_알리지도_않는다() {
        // when
        useCase(
                        (kind, stationCode) -> {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("종료 중이라 실패");
                        })
                .refreshIfDue();

        // then
        assertThat(Thread.interrupted()).isTrue();
        assertThat(requested).containsExactly("WEEKDAY K335");
        assertThat(alerts).isEmpty();
    }

    @Test
    void 성공_기록을_읽지_못하면_받지_않고_한_번만_알린다() {
        // given
        history.failToRead();

        // when
        useCase().refreshIfDue();

        // then
        assertThat(requested).isEmpty();
        assertThat(alerts).hasSize(1);
        assertThat(alerts.getFirst().detail()).contains("DB 연결 실패");
    }

    private RefreshTimetableUseCase useCase() {
        return useCase((kind, stationCode) -> ROWS);
    }

    private RefreshTimetableUseCase failingAt(String failing) {
        return useCase((kind, stationCode) -> {
            if (stationCode.equals(failing)) {
                throw new IllegalStateException("응답 없음");
            }
            return ROWS;
        });
    }

    private RefreshTimetableUseCase useCase(TimetableSource source) {
        return new RefreshTimetableUseCase(
                LINE,
                (kind, stationCode) -> {
                    requested.add(kind + " " + stationCode);
                    return source.fetch(kind, stationCode);
                },
                (kind, stationCode, rows, now) -> saved.add(kind + " " + stationCode),
                history,
                TransactionOperations.withoutTransaction(),
                alerts::add,
                clock,
                Duration.ZERO);
    }

    private static Station station(String code, String seoulId, String name) {
        return new Station(code, seoulId, name, 1, null, true);
    }

    private static final class FakeHistory implements BatchHistory {

        private final Map<String, Instant> successes = new HashMap<>();
        private boolean unreadable;

        void failToRead() {
            unreadable = true;
        }

        @Override
        public Optional<Instant> lastSuccess(String batch) {
            if (unreadable) {
                throw new IllegalStateException("DB 연결 실패");
            }
            return Optional.ofNullable(successes.get(batch));
        }

        @Override
        public void recordSuccess(String batch, Instant at) {
            successes.put(batch, at);
        }
    }
}
