package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.CollectorLock;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;

// 한 차례만 처리하고 기다릴 시간을 돌려준다. 시간을 실제로 흘리지 않고 시험하려고 반복은 부르는 쪽에 둔다.
@Slf4j
public final class PollingRunner {

    private final CollectPositionsUseCase collect;
    private final PollingSchedule schedule;
    private final Pacer pacer;
    private final DailyCallBudget budget;
    private final CollectorLock lock;
    private final Clock clock;
    private Boolean lastHeld;
    private boolean budgetExhausted;

    public PollingRunner(
            CollectPositionsUseCase collect,
            PollingSchedule schedule,
            DailyCallBudget budget,
            CollectorLock lock,
            Clock clock) {
        this.collect = collect;
        this.schedule = schedule;
        this.pacer = new Pacer(schedule);
        this.budget = budget;
        this.lock = lock;
        this.clock = clock;
    }

    public Duration runOnce() {
        Instant startedAt = clock.instant();
        try {
            pollIfAllowed(startedAt);
        } catch (PositionSourceException e) {
            log.warn("서울 위치를 받지 못했다 ({})", e.getKind(), e);
        } catch (RuntimeException e) {
            // 한 번의 오류로 반복이 멈추면 수집이 조용히 끊겨서, 남기고 다음 차례로 넘어간다.
            log.error("수집 차례가 예상하지 못한 오류로 끝났다", e);
        }
        return pacer.delayAfter(startedAt, clock.instant());
    }

    // 잠금을 예산보다 먼저 봐야 대기 중인 worker가 예산을 쓰지 않는다.
    private void pollIfAllowed(Instant now) {
        if (schedule.intervalAt(AppTimeZone.inKst(now)).isEmpty()) {
            return;
        }
        if (!holdsLock()) {
            return;
        }
        if (!withinBudget(now)) {
            return;
        }
        CollectResult result = collect.collectOnce();
        log.info("수집: 받음 {}, 저장 {}, 버린 행 {}", result.fetched(), result.stored(), result.skipped());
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
