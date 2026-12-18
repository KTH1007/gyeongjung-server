package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

public final class Pacer {

    private final PollingSchedule schedule;

    public Pacer(PollingSchedule schedule) {
        this.schedule = schedule;
    }

    // 간격을 끝난 시각이 아니라 시작한 시각에서 재야, 호출이 걸린 시간만큼 간격이 늘어나지 않는다.
    public Duration delayAfter(Instant startedAt, Instant finishedAt) {
        Duration delay = Duration.between(finishedAt, nextCallAt(startedAt, finishedAt));
        return delay.isNegative() ? Duration.ZERO : delay;
    }

    // 이번 간격을 더한 시각이 아직 운행 시간이면 그때 부르고, 아니면 다음 첫 구간 시작에 부른다.
    private Instant nextCallAt(Instant startedAt, Instant finishedAt) {
        Optional<Duration> interval = schedule.intervalAt(AppTimeZone.inKst(startedAt));
        if (interval.isEmpty()) {
            return firstWindowAfter(finishedAt);
        }
        Instant next = startedAt.plus(interval.get());
        if (schedule.intervalAt(AppTimeZone.inKst(next)).isEmpty()) {
            return firstWindowAfter(finishedAt);
        }
        return next;
    }

    private Instant firstWindowAfter(Instant time) {
        return schedule.nextWindowStart(AppTimeZone.inKst(time)).toInstant();
    }
}
