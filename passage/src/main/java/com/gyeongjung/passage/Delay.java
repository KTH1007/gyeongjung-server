package com.gyeongjung.passage;

import java.time.Duration;
import java.time.Instant;

// 판정할 수 없으면 minutes가 null이다.
public record Delay(DelayStatus status, Integer minutes) {

    public static final Delay UNKNOWN = new Delay(DelayStatus.UNKNOWN, null);

    private static final Duration THRESHOLD = Duration.ofMinutes(2);
    // 시간표의 도착 시각은 진입을 본 시각과 가장 가깝다. 통과의 36%는 도착만 보이고, 도착은 진입보다 1분쯤 늦다.
    private static final Duration FROM_ENTRY_TO_ARRIVAL = Duration.ofSeconds(50);

    public static Delay of(Instant scheduledAt, Instant enteredAt, Instant arrivedAt) {
        if (scheduledAt == null) {
            return UNKNOWN;
        }
        Duration late = Duration.between(scheduledAt, entryTime(enteredAt, arrivedAt));
        if (late.isNegative()) {
            return new Delay(DelayStatus.ON_TIME, 0);
        }
        DelayStatus status =
                late.compareTo(THRESHOLD) < 0 ? DelayStatus.ON_TIME : DelayStatus.DELAYED;
        return new Delay(status, (int) late.toMinutes());
    }

    // 드물게 도착이 먼저 오고 진입이 1분쯤 뒤에 온다. 그때 늦게 온 진입을 쓰면 그만큼 더 늦은 것으로 나온다.
    private static Instant entryTime(Instant enteredAt, Instant arrivedAt) {
        boolean arrivedFirst =
                enteredAt == null || (arrivedAt != null && arrivedAt.isBefore(enteredAt));
        return arrivedFirst ? arrivedAt.minus(FROM_ENTRY_TO_ARRIVAL) : enteredAt;
    }
}
