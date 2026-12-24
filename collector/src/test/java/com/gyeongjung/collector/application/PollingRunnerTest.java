package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.InMemoryCollectionGapStore.Opened;
import com.gyeongjung.collector.application.port.out.CollectorLock;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.shared.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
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
    private final InMemoryCollectionGapStore gaps = new InMemoryCollectionGapStore();
    private final List<OpsAlert> alerts = new ArrayList<>();
    private final MutableClock clock = new MutableClock(DAYTIME);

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
        assertThat(delay).isEqualTo(Duration.ofMinutes(120));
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

    @Test
    void 수집하는_동안_MDC에_pollId가_있고_차례가_끝나면_지운다() {
        // when
        runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.pollIds).singleElement().asString().matches("[0-9a-f]{8}");
        assertThat(MDC.get("pollId")).isNull();
    }

    @Test
    void 차례마다_다른_pollId를_쓴다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        runner.runOnce();

        // when
        runner.runOnce();

        // then
        assertThat(source.pollIds).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void 수집이_실패해도_차례가_끝나면_pollId를_지운다() {
        // given
        source.failNext(new IllegalStateException("DB 연결 실패"));

        // when
        runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.pollIds).hasSize(1);
        assertThat(MDC.get("pollId")).isNull();
    }

    @Test
    void 운행_시간에_5분_넘게_실패하면_끊김을_알린다() {
        // given
        source.failAlways(PositionSourceException.transport("시간 초과", null));

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 5);

        // then
        assertThat(gaps.opened).containsExactly(new Opened(DAYTIME, "TRANSPORT"));
        assertThat(alerts)
                .singleElement()
                .satisfies(alert -> assertThat(alert.title()).isEqualTo("수집 끊김"));
    }

    @Test
    void 데이터_없음_응답은_성공이라_갭을_닫는다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        source.failAlways(PositionSourceException.transport("시간 초과", null));
        runEvery90Seconds(runner, 5);

        // when
        source.recover();
        clock.set(clock.instant().plusSeconds(90));
        runner.runOnce();

        // then
        assertThat(gaps.closed).hasSize(1);
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("수집 끊김", "수집 복구");
    }

    @Test
    void 예산이_바닥나면_끊김으로_센다() {
        // given
        ledger.preset(DAY, DailyCallBudget.DAILY_LIMIT);

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 5);

        // then
        assertThat(gaps.opened).extracting(Opened::reason).containsExactly("BUDGET");
    }

    @Test
    void 예상하지_못한_예외는_ERROR로_센다() {
        // given
        source.failAlways(new IllegalStateException("DB 연결 실패"));

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 5);

        // then
        assertThat(gaps.opened).extracting(Opened::reason).containsExactly("ERROR");
    }

    @Test
    void 대기_worker는_끊김을_세지_않는다() {
        // given
        lock.available = false;

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 5);

        // then
        assertThat(alerts).isEmpty();
    }

    // 이미 다른 worker가 이어받았다. 여기서 연 끊김은 닫을 worker가 없어 다음 재시작 때까지 늘어난다.
    @Test
    void 부르는_사이_잠금을_잃었으면_끊김을_세지_않는다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        source.failAlways(PositionSourceException.transport("시간 초과", null));
        runEvery90Seconds(runner, 3);

        // when
        source.whileFetching = () -> lock.available = false;
        clock.set(clock.instant().plusSeconds(90));
        runner.runOnce();

        // then
        assertThat(gaps.opened).isEmpty();
        assertThat(alerts).isEmpty();
    }

    // DB에 남는 마지막 성공 시각과 같아야 재시작한 worker가 같은 끊김을 알아본다.
    @Test
    void 끊김은_응답을_받은_시각부터_센다() {
        // given
        PollingRunner runner = runnerAt(DAYTIME);
        Instant fetchedAt = DAYTIME.plusSeconds(2);
        source.whileFetching = () -> clock.set(fetchedAt);
        runner.runOnce();

        // when
        source.whileFetching = () -> {};
        source.failAlways(PositionSourceException.transport("시간 초과", null));
        runEvery90Seconds(runner, 5);

        // then
        assertThat(gaps.opened).containsExactly(new Opened(fetchedAt, "TRANSPORT"));
    }

    @Test
    void 운행_시간_밖에는_끊김을_세지_않는다() {
        // given
        source.failAlways(PositionSourceException.transport("시간 초과", null));

        // when
        runEvery90Seconds(runnerAt(NIGHT), 5);

        // then
        assertThat(alerts).isEmpty();
    }

    @Test
    void 끊김_기록이_실패해도_반복은_멈추지_않는다() {
        // given
        gaps.failOnOpen = true;
        source.failAlways(PositionSourceException.transport("시간 초과", null));
        PollingRunner runner = runnerAt(DAYTIME);

        // when
        runEvery90Seconds(runner, 5);
        Duration delay = runner.runOnce();

        // then
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
        assertThat(source.calls).isEqualTo(7);
        assertThat(alerts).hasSize(1);
    }

    @Test
    void 잠금을_얻으면_꺼져_있던_동안의_끊김을_한_번_센다() {
        // given
        gaps.lastCollectedAt = Optional.of(DAYTIME.minusSeconds(600));

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 2);

        // then
        assertThat(gaps.opened).containsExactly(new Opened(DAYTIME.minusSeconds(600), "RESTART"));
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("수집 끊김", "수집 복구");
    }

    @Test
    void 대기_worker는_꺼져_있던_동안의_끊김을_세지_않는다() {
        // given
        lock.available = false;
        gaps.lastCollectedAt = Optional.of(DAYTIME.minusSeconds(600));

        // when
        runEvery90Seconds(runnerAt(DAYTIME), 2);

        // then
        assertThat(gaps.opened).isEmpty();
    }

    @Test
    void 끊김_복구가_실패해도_수집은_계속한다() {
        // given
        gaps.failOnReconcile = true;

        // when
        Duration delay = runnerAt(DAYTIME).runOnce();

        // then
        assertThat(source.calls).isEqualTo(1);
        assertThat(delay).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    void 끊김_복구가_실패하면_다음_차례에_잠금을_얻은_시각으로_다시_센다() {
        // given
        gaps.failOnReconcile = true;
        gaps.lastCollectedAt = Optional.of(DAYTIME.minusSeconds(600));
        PollingRunner runner = runnerAt(DAYTIME);
        runner.runOnce();

        // when
        gaps.failOnReconcile = false;
        clock.set(DAYTIME.plusSeconds(90));
        runner.runOnce();

        // then
        assertThat(gaps.opened).containsExactly(new Opened(DAYTIME.minusSeconds(600), "RESTART"));
        assertThat(alerts.getFirst().detail()).contains("10분째");
    }

    // 첫 차례를 포함해 1 + times번 돌리고, 차례마다 90초씩 시간을 흘린다.
    private void runEvery90Seconds(PollingRunner runner, int times) {
        runner.runOnce();
        for (int i = 0; i < times; i++) {
            clock.set(clock.instant().plusSeconds(90));
            runner.runOnce();
        }
    }

    private PollingRunner runnerAt(Instant now) {
        CollectPositionsUseCase collect =
                new CollectPositionsUseCase(
                        source,
                        new InMemoryPositionEventStore(),
                        ledger,
                        event -> {},
                        TransactionOperations.withoutTransaction(),
                        new InMemoryPollMetrics());
        clock.set(now);
        return new PollingRunner(
                collect,
                new DailyCallBudget(ledger),
                lock,
                new GapTracker(gaps, alerts::add, new PollingSchedule()),
                clock);
    }

    private final class CountingSource implements PositionSource {
        int calls;
        final List<String> pollIds = new ArrayList<>();
        Runnable whileFetching = () -> {};
        private RuntimeException nextFailure;
        private RuntimeException alwaysFailure;

        void failNext(RuntimeException failure) {
            nextFailure = failure;
        }

        void failAlways(RuntimeException failure) {
            alwaysFailure = failure;
        }

        // 빈 스냅샷을 돌려준다. 서울이 데이터 없음(INFO-200)을 준 것과 같다.
        void recover() {
            alwaysFailure = null;
        }

        @Override
        public PositionSnapshot fetch() {
            calls++;
            pollIds.add(MDC.get("pollId"));
            whileFetching.run();
            if (nextFailure != null) {
                RuntimeException failure = nextFailure;
                nextFailure = null;
                throw failure;
            }
            if (alwaysFailure != null) {
                throw alwaysFailure;
            }
            return new PositionSnapshot(clock.instant(), List.of(), 0);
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
