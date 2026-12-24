package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.CollectorLock;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

// 한 차례만 처리하고 기다릴 시간을 돌려준다. 시간을 실제로 흘리지 않고 시험하려고 반복은 부르는 쪽에 둔다.
@Slf4j
public final class PollingRunner {

    private static final String POLL_ID = "pollId";
    private static final int POLL_ID_LENGTH = 8;

    private final CollectPositionsUseCase collect;
    private final PollingSchedule schedule;
    private final Pacer pacer;
    private final DailyCallBudget budget;
    private final CollectorLock lock;
    private final GapTracker gaps;
    private final Clock clock;
    private Boolean lastHeld;
    private boolean budgetExhausted;
    // 재조정이 실패하면 다음 차례에 같은 시각으로 다시 한다. 끝나면 null.
    private Instant reconcileFrom;

    public PollingRunner(
            CollectPositionsUseCase collect,
            DailyCallBudget budget,
            CollectorLock lock,
            GapTracker gaps,
            Clock clock) {
        this.collect = collect;
        this.schedule = new PollingSchedule();
        this.pacer = new Pacer(schedule);
        this.budget = budget;
        this.lock = lock;
        this.gaps = gaps;
        this.clock = clock;
    }

    public Duration runOnce() {
        Instant startedAt = clock.instant();
        // 같은 스레드가 다음 차례에도 쓰여서, 지우지 않으면 이 차례의 ID가 다음 로그에 남는다.
        MDC.put(POLL_ID, newPollId());
        try {
            pollSafely(startedAt);
        } finally {
            MDC.remove(POLL_ID);
        }
        return pacer.delayAfter(startedAt, clock.instant());
    }

    private void pollSafely(Instant startedAt) {
        try {
            pollIfAllowed(startedAt);
        } catch (PositionSourceException e) {
            log.warn("서울 위치를 받지 못했다 ({})", e.getKind(), e);
            recordFailure(startedAt, e.getKind().name());
        } catch (RuntimeException e) {
            // 한 번의 오류로 반복이 멈추면 수집이 조용히 끊겨서, 남기고 다음 차례로 넘어간다.
            log.error("수집 차례가 예상하지 못한 오류로 끝났다", e);
            recordFailure(startedAt, "ERROR");
        }
    }

    private static String newPollId() {
        return UUID.randomUUID().toString().substring(0, POLL_ID_LENGTH);
    }

    // 잠금을 예산보다 먼저 봐야 대기 중인 worker가 예산을 쓰지 않는다.
    private void pollIfAllowed(Instant now) {
        if (schedule.intervalAt(AppTimeZone.inKst(now)).isEmpty()) {
            return;
        }
        boolean wasCollecting = collecting();
        if (!holdsLock()) {
            return;
        }
        // 잠금을 새로 얻었으면 이 worker가 수집하지 않던 동안의 끊김을 센다.
        if (!wasCollecting) {
            reconcileFrom = now;
        }
        if (reconcileFrom != null) {
            reconcileGaps();
        }
        if (!withinBudget(now)) {
            recordFailure(now, "BUDGET");
            return;
        }
        CollectResult result = collect.collectOnce();
        log.info("수집: 받음 {}, 저장 {}, 버린 행 {}", result.fetched(), result.stored(), result.skipped());
        // DB에 남긴 성공 시각과 같은 값을 써야, 재시작한 worker가 이미 기록한 끊김을 알아본다.
        recordSuccess(result.fetchedAt());
    }

    private void reconcileGaps() {
        try {
            gaps.reconcile(reconcileFrom);
            reconcileFrom = null;
        } catch (RuntimeException e) {
            log.error("꺼져 있던 동안의 끊김을 세지 못했다", e);
        }
    }

    // 기록하다 난 예외가 runOnce 밖으로 나가면 다음 차례 예약이 끊겨서, 기록 실패는 여기서 끝낸다.
    private void recordSuccess(Instant now) {
        try {
            gaps.onSuccess(now);
        } catch (RuntimeException e) {
            log.error("수집 복구를 기록하지 못했다", e);
        }
    }

    // 부르는 사이 잠금을 잃었으면 다른 worker가 이어받았다. 여기서 연 끊김은 닫을 worker가 없어 다시 확인한다.
    private void recordFailure(Instant now, String reason) {
        if (!collecting() || !holdsLock()) {
            return;
        }
        try {
            gaps.onFailure(now, reason);
        } catch (RuntimeException e) {
            log.error("수집 끊김을 기록하지 못했다", e);
        }
    }

    // 잠금을 쥔 worker만 수집하므로 끊김도 그 worker만 센다.
    private boolean collecting() {
        return Boolean.TRUE.equals(lastHeld);
    }

    // 차례마다 남기면 대기 worker가 하루 수백 줄을 쌓아서, 상태가 바뀔 때만 남긴다.
    private boolean holdsLock() {
        boolean held = lock.tryAcquire();
        if (Boolean.valueOf(held).equals(lastHeld)) {
            return held;
        }
        lastHeld = held;
        if (held) {
            log.info("수집 잠금을 얻었다");
        } else {
            log.warn("다른 worker가 수집 잠금을 쥐고 있어 대기한다");
        }
        return held;
    }

    private boolean withinBudget(Instant now) {
        boolean allowed = budget.tryAcquire(now);
        if (!allowed && !budgetExhausted) {
            log.warn("하루 호출 예산({}회)을 다 써서 KST 자정까지 부르지 않는다", DailyCallBudget.DAILY_LIMIT);
        }
        budgetExhausted = !allowed;
        return allowed;
    }
}
