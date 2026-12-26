package com.gyeongjung.status.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Optional;

public record CollectionState(Status status, Instant lastCollectedAt) {

    public enum Status {
        OK,
        DELAYED,
        CLOSED
    }

    private static final Duration DELAYED_AFTER = Duration.ofMinutes(5);
    private static final PollingSchedule SCHEDULE = new PollingSchedule();

    public static CollectionState of(Instant now, Optional<Instant> lastCollectedAt) {
        Instant last = lastCollectedAt.orElse(null);
        ZonedDateTime kst = AppTimeZone.inKst(now);
        if (SCHEDULE.intervalAt(kst).isEmpty()) {
            return new CollectionState(Status.CLOSED, last);
        }
        // 밤에는 수집하지 않으므로, 첫 수집 전에 어젯밤 시각만 보고 지연이라고 하지 않게 오늘 시작 시각부터 센다.
        Instant quietSince = SCHEDULE.nextWindowStart(kst).minusDays(1).toInstant();
        if (last != null && last.isAfter(quietSince)) {
            quietSince = last;
        }
        boolean delayed = quietSince.plus(DELAYED_AFTER).isBefore(now);
        return new CollectionState(delayed ? Status.DELAYED : Status.OK, last);
    }
}
