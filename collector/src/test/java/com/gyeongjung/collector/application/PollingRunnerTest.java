package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.CollectorLock;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

class PollingRunnerTest {

    // KST 2026-11-10 10:00 (90초 구간)
    private static final Instant DAYTIME = Instant.parse("2026-11-10T01:00:00Z");
    // KST 2026-11-10 03:00 (운행 시간 밖)
    private static final Instant NIGHT = Instant.parse("2026-11-09T18:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);

    private final CountingSource source = new CountingSource();
    private final InMemoryApiCallLedger ledger = new InMemoryApiCallLedger();
    private final SwitchableLock lock = new SwitchableLock();

    @Test
    void 운행_시간에는_한_번_부르고_간격만큼_기다린다() {
        // when
        Duration delay = runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.calls).isEqualTo(1);
        assertThat(ledger.callsOn(DAY)).isEqualTo(1);
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void 운행_시간_밖에는_부르지_않고_첫_구간까지_기다린다() {
        // when
        Duration delay = runnerAt(NIGHT).runOnce();

        // then
        assertThat(source.calls).isZero();
        assertThat(lock.attempts).isZero();
        assertThat(delay).isEqualTo(Duration.ofMinutes(150));
    }

    @Test
    void 잠금이_없으면_부르지_않고_예산도_쓰지_않는다() {
        // given
        lock.available = false;

        // when
        Duration delay = runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.calls).isZero();
        assertThat(ledger.callsOn(DAY)).isZero();
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void 잠금을_다시_얻으면_다음_차례에_부른다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        lock.available = false;
        runner.runOnce();

        // when
        lock.available = true;
        runner.runOnce();

        // then
        assertThat(source.calls).isEqualTo(1);
    }

    @Test
    void 예산이_바닥나면_부르지_않는다() {
        // given
        ledger.preset(DAY, DailyCallBudget.DAILY_LIMIT);

        // when
        Duration delay = runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.calls).isZero();
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void 호출이_실패해도_다음_차례에_다시_부른다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        source.failNext(PositionSourceException.transport("시간 초과", null));

        // when
        Duration delay = runner.runOnce();
        runner.runOnce();

        // then
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
        assertThat(source.calls).isEqualTo(2);
        // 서울은 실패한 호출도 셀 것으로 보고 예산에서 뺀다.
        assertThat(ledger.callsOn(DAY)).isEqualTo(2);
    }

    @Test
    void 예상하지_못한_예외도_반복을_멈추지_않는다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        source.failNext(new IllegalStateException("DB 연결 실패"));

        // when
        Duration delay = runner.runOnce();

        // then
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
    }

    private PollingRunner runnerAt(Instant now) {
        CollectPositionsUseCase collect =
                new CollectPositionsUseCase(
                        source,
                        new InMemoryPositionEventStore(),
                        event -> {},
                        TransactionOperations.withoutTransaction());
        return new PollingRunner(
                collect,
                new PollingSchedule(),
                new DailyCallBudget(ledger),
                lock,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static final class CountingSource implements PositionSource {
        int calls;
        private RuntimeException nextFailure;

        void failNext(RuntimeException failure) {
            nextFailure = failure;
        }

        @Override
        public PositionSnapshot fetch() {
            calls++;
            if (nextFailure != null) {
                RuntimeException failure = nextFailure;
                nextFailure = null;
                throw failure;
            }
            return new PositionSnapshot(DAYTIME, List.of(), 0);
        }
    }

    private static final class SwitchableLock implements CollectorLock {
        boolean available = true;
        int attempts;

        @Override
        public boolean tryAcquire() {
            attempts++;
            return available;
        }

        @Override
        public void release() {}
    }
}
