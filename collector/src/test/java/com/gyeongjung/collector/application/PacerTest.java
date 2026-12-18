package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class PacerTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);

    private final Pacer pacer = new Pacer(new PollingSchedule());

    @Test
    void 간격보다_빨리_끝나면_남은_시간만큼_기다린다() {
        // when
        Duration delay = pacer.delayAfter(kst(10, 0, 0), kst(10, 0, 10));

        // then
        assertThat(delay).isEqualTo(Duration.ofSeconds(80));
    }

    @Test
    void 간격보다_오래_걸리면_기다리지_않는다() {
        // when
        Duration delay = pacer.delayAfter(kst(10, 0, 0), kst(10, 1, 40));

        // then
        assertThat(delay).isZero();
    }

    @Test
    void 출근_구간은_60초_간격으로_기다린다() {
        // when
        Duration delay = pacer.delayAfter(kst(7, 0, 0), kst(7, 0, 5));

        // then
        assertThat(delay).isEqualTo(Duration.ofSeconds(55));
    }

    @Test
    void 구간이_바뀌는_순간에_걸친_호출은_시작한_시각의_간격을_쓴다() {
        // when
        Duration delay = pacer.delayAfter(kst(6, 29, 50), kst(6, 29, 55));

        // then
        // 06:29:50은 90초 구간이라 다음 호출은 06:31:20이다.
        assertThat(delay).isEqualTo(Duration.ofSeconds(85));
    }

    @Test
    void 다음_호출이_운행_시간_밖이면_다음_운행_시작까지_기다린다() {
        // when
        Duration delay = pacer.delayAfter(kst(0, 59, 0), kst(0, 59, 5));

        // then
        // 다음 차례인 01:00:30은 운행 시간 밖이라 05:30까지 기다린다.
        assertThat(delay).isEqualTo(Duration.between(kst(0, 59, 5), kst(5, 30, 0)));
    }

    private static Instant kst(int hour, int minute, int second) {
        return DAY.atTime(LocalTime.of(hour, minute, second)).atZone(AppTimeZone.KST).toInstant();
    }
}
