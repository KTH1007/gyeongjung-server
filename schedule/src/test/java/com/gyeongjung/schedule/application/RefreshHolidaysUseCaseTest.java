package com.gyeongjung.schedule.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.schedule.application.port.out.HolidaySource;
import com.gyeongjung.shared.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

class RefreshHolidaysUseCaseTest {

    // KST로는 2027-01-01 01:00이라 UTC로 달을 구하면 한 달 어긋난다.
    private static final Instant NOW = Instant.parse("2026-12-31T16:00:00Z");
    private static final YearMonth JANUARY = YearMonth.of(2027, 1);
    private static final YearMonth DECEMBER = YearMonth.of(2027, 12);

    private final MutableClock clock = new MutableClock(NOW);
    private final List<YearMonth> requested = new ArrayList<>();
    private final List<Holiday> saved = new ArrayList<>();
    private final FakeHistory history = new FakeHistory();
    private final List<OpsAlert> alerts = new ArrayList<>();

    @Test
    void 처음이면_이번_달부터_12개월치를_받아_저장한다() {
        // when
        useCase().refreshIfDue();

        // then
        assertThat(requested).hasSize(12).startsWith(JANUARY).endsWith(DECEMBER);
        assertThat(saved).hasSize(12);
        assertThat(history.lastSuccess("holiday")).contains(NOW);
        assertThat(alerts).isEmpty();
    }

    @Test
    void 마지막_성공에서_7일이_지나지_않았으면_받지_않는다() {
        // given
        history.recordSuccess("holiday", NOW.minus(Duration.ofDays(7)).plusSeconds(1));

        // when
        useCase().refreshIfDue();

        // then
        assertThat(requested).isEmpty();
    }

    @Test
    void 마지막_성공에서_7일이_지나면_다시_받는다() {
        // given
        history.recordSuccess("holiday", NOW.minus(Duration.ofDays(7)));

        // when
        useCase().refreshIfDue();

        // then
        assertThat(saved).hasSize(12);
        assertThat(history.lastSuccess("holiday")).contains(NOW);
    }

    @Test
    void 중간에_받기를_실패하면_아무것도_저장하지_않고_알린다() {
        // when
        failingAt(DECEMBER).refreshIfDue();

        // then
        assertThat(saved).isEmpty();
        assertThat(history.lastSuccess("holiday")).isEmpty();
        assertThat(alerts).hasSize(1);
        assertThat(alerts.getFirst().detail()).contains("응답 없음");
    }

    @Test
    void 실패한_뒤_다시_확인하면_바로_다시_받는다() {
        // given
        failingAt(JANUARY).refreshIfDue();

        // when
        useCase().refreshIfDue();

        // then
        assertThat(saved).hasSize(12);
    }

    @Test
    void 일_년_동안_공휴일이_하나도_없으면_실패로_본다() {
        // when
        emptySource().refreshIfDue();

        // then
        assertThat(history.lastSuccess("holiday")).isEmpty();
        assertThat(alerts).hasSize(1);
    }

    private RefreshHolidaysUseCase useCase() {
        return useCase(month -> List.of(firstDayOf(month)));
    }

    private RefreshHolidaysUseCase failingAt(YearMonth failing) {
        return useCase(month -> {
            if (month.equals(failing)) {
                throw new IllegalStateException("응답 없음");
            }
            return List.of(firstDayOf(month));
        });
    }

    private RefreshHolidaysUseCase emptySource() {
        return useCase(month -> List.of());
    }

    private RefreshHolidaysUseCase useCase(HolidaySource source) {
        return new RefreshHolidaysUseCase(
                month -> {
                    requested.add(month);
                    return source.fetch(month);
                },
                (holidays, now) -> saved.addAll(holidays),
                history,
                TransactionOperations.withoutTransaction(),
                alerts::add,
                clock);
    }

    private static Holiday firstDayOf(YearMonth month) {
        LocalDate date = month.atDay(1);
        return new Holiday(date, date + " 공휴일");
    }

    private static final class FakeHistory implements BatchHistory {

        private final Map<String, Instant> successes = new HashMap<>();

        @Override
        public Optional<Instant> lastSuccess(String batch) {
            return Optional.ofNullable(successes.get(batch));
        }

        @Override
        public void recordSuccess(String batch, Instant at) {
            successes.put(batch, at);
        }
    }
}
