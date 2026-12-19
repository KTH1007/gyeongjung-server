package com.gyeongjung.collector;

import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

public final class PollingSchedule {

    // 하루 한도(1,000회, 개발과 같은 키) 안에서 약 900회가 되도록 출퇴근만 60초, 나머지는 90초로 한다.
    private static final List<Window> WINDOWS =
            List.of(
                    new Window(LocalTime.of(5, 30), LocalTime.of(6, 30), Duration.ofSeconds(90)),
                    new Window(LocalTime.of(6, 30), LocalTime.of(9, 30), Duration.ofSeconds(60)),
                    new Window(LocalTime.of(9, 30), LocalTime.of(17, 30), Duration.ofSeconds(90)),
                    new Window(LocalTime.of(17, 30), LocalTime.of(20, 30), Duration.ofSeconds(60)),
                    new Window(LocalTime.of(20, 30), LocalTime.of(1, 0), Duration.ofSeconds(90)));

    private static final LocalTime FIRST_START = WINDOWS.getFirst().start();
    private static final LocalTime LAST_END = WINDOWS.getLast().end();

    public Optional<Duration> intervalAt(ZonedDateTime time) {
        LocalTime kst = time.withZoneSameInstant(AppTimeZone.KST).toLocalTime();
        return WINDOWS.stream().filter(w -> w.contains(kst)).findFirst().map(Window::interval);
    }

    public ZonedDateTime nextWindowStart(ZonedDateTime time) {
        ZonedDateTime kst = time.withZoneSameInstant(AppTimeZone.KST);
        ZonedDateTime start = kst.toLocalDate().atTime(FIRST_START).atZone(AppTimeZone.KST);
        return start.isAfter(kst) ? start : start.plusDays(1);
    }

    public ZonedDateTime nextWindowEnd(ZonedDateTime time) {
        ZonedDateTime kst = time.withZoneSameInstant(AppTimeZone.KST);
        ZonedDateTime end = kst.toLocalDate().atTime(LAST_END).atZone(AppTimeZone.KST);
        return end.isAfter(kst) ? end : end.plusDays(1);
    }

    public int expectedDailyCalls() {
        return Math.toIntExact(WINDOWS.stream().mapToLong(Window::calls).sum());
    }

    private record Window(LocalTime start, LocalTime end, Duration interval) {

        // 마지막 구간은 자정을 넘겨 끝(01:00)이 시작(20:30)보다 앞선다.
        boolean contains(LocalTime time) {
            if (start.isBefore(end)) {
                return !time.isBefore(start) && time.isBefore(end);
            }
            return !time.isBefore(start) || time.isBefore(end);
        }

        long calls() {
            Duration length = Duration.between(start, end);
            if (length.isNegative()) {
                length = length.plusDays(1);
            }
            return length.dividedBy(interval);
        }
    }
}
