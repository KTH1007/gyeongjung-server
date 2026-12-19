package com.gyeongjung.collector;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PollingScheduleTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);

    private final PollingSchedule schedule = new PollingSchedule();

    @ParameterizedTest
    @CsvSource({
        "05:30:00, 90",
        "06:29:59, 90",
        "06:30:00, 60",
        "09:29:59, 60",
        "09:30:00, 90",
        "17:29:59, 90",
        "17:30:00, 60",
        "20:29:59, 60",
        "20:30:00, 90",
        "23:59:59, 90",
        "00:00:00, 90",
        "00:59:59, 90"
    })
    void 운행_시간에는_구간별_간격을_준다(LocalTime time, long seconds) {
        // when
        Optional<Duration> interval = schedule.intervalAt(kst(time));

        // then
        assertThat(interval).contains(Duration.ofSeconds(seconds));
    }

    @ParameterizedTest
    @CsvSource({"01:00:00", "03:00:00", "05:29:59"})
    void 운행_시간_밖에는_간격이_없다(LocalTime time) {
        // when
        Optional<Duration> interval = schedule.intervalAt(kst(time));

        // then
        assertThat(interval).isEmpty();
    }

    @Test
    void KST가_아닌_시각도_KST로_바꿔_판단한다() {
        // given
        ZonedDateTime utc = ZonedDateTime.of(DAY, LocalTime.of(21, 30), ZoneOffset.UTC);

        // when
        Optional<Duration> interval = schedule.intervalAt(utc);

        // then
        // UTC 21:30은 KST 다음 날 06:30(출근 구간)이다.
        assertThat(interval).contains(Duration.ofSeconds(60));
    }

    @Test
    void 운행이_끝난_새벽에는_그날_0530이_다음_시작이다() {
        // when
        ZonedDateTime next = schedule.nextWindowStart(kst(LocalTime.of(1, 0)));

        // then
        assertThat(next).isEqualTo(kst(LocalTime.of(5, 30)));
    }

    @Test
    void 운행_중이면_다음_날_0530이_다음_시작이다() {
        // when
        ZonedDateTime next = schedule.nextWindowStart(kst(LocalTime.of(23, 0)));

        // then
        assertThat(next).isEqualTo(kst(LocalTime.of(5, 30)).plusDays(1));
    }

    @Test
    void 하루_예상_호출은_900건이다() {
        // when
        int calls = schedule.expectedDailyCalls();

        // then
        // 서울 API 한도(하루 1,000회) 안에서 예산(950)에 여유를 남긴다.
        assertThat(calls).isEqualTo(900);
    }

    @Test
    void 운행_끝은_그_시각_뒤에_처음_오는_01시다() {
        // when & then
        assertThat(schedule.nextWindowEnd(kst(LocalTime.of(0, 30))))
                .isEqualTo(kst(LocalTime.of(1, 0)));
        assertThat(schedule.nextWindowEnd(kst(LocalTime.of(10, 0))))
                .isEqualTo(kst(LocalTime.of(1, 0)).plusDays(1));
        assertThat(schedule.nextWindowEnd(kst(LocalTime.of(1, 0))))
                .isEqualTo(kst(LocalTime.of(1, 0)).plusDays(1));
    }

    private static ZonedDateTime kst(LocalTime time) {
        return ZonedDateTime.of(DAY, time, AppTimeZone.KST);
    }
}
