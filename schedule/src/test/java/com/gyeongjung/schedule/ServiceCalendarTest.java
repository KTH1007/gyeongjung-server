package com.gyeongjung.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.AppTimeZone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ServiceCalendarTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 28);
    private static final LocalDate SATURDAY = LocalDate.of(2026, 12, 26);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 27);
    private static final LocalDate CHRISTMAS_FRIDAY = LocalDate.of(2026, 12, 25);

    private final ServiceCalendar calendar =
            new ServiceCalendar(Set.of(CHRISTMAS_FRIDAY)::contains);

    @Test
    void 새벽_4시_전에_지난_열차는_전날_운행일이다() {
        // given
        Instant justBeforeFour = AppTimeZone.parseKst("2026-12-28 03:59:59");

        // when
        LocalDate serviceDate = calendar.serviceDate(justBeforeFour);

        // then
        assertThat(serviceDate).isEqualTo(SUNDAY);
    }

    @Test
    void 새벽_4시부터는_당일_운행일이다() {
        // given
        Instant four = AppTimeZone.parseKst("2026-12-28 04:00:00");

        // when
        LocalDate serviceDate = calendar.serviceDate(four);

        // then
        assertThat(serviceDate).isEqualTo(MONDAY);
    }

    @Test
    void 운행일의_초도_새벽_4시에_다시_센다() {
        // given
        LocalTime four = LocalTime.of(4, 0);

        // when
        int lastSecond = ServiceCalendar.secondsOfServiceDay(four.minusSeconds(1));
        int firstSecond = ServiceCalendar.secondsOfServiceDay(four);

        // then
        assertThat(lastSecond).isEqualTo(28 * 3600 - 1);
        assertThat(firstSecond).isEqualTo(4 * 3600);
    }

    @Test
    void 운행일의_초를_실제_시각으로_바꾼다() {
        // given
        int at0810 = ServiceCalendar.secondsOfServiceDay(LocalTime.of(8, 10));
        int at0017 = ServiceCalendar.secondsOfServiceDay(LocalTime.of(0, 17));

        // when & then
        assertThat(ServiceCalendar.instantOf(SUNDAY, at0810))
                .isEqualTo(AppTimeZone.parseKst("2026-12-27 08:10:00"));
        assertThat(ServiceCalendar.instantOf(SUNDAY, at0017))
                .isEqualTo(AppTimeZone.parseKst("2026-12-28 00:17:00"));
    }

    @Test
    void 평일은_평일표를_쓴다() {
        assertThat(calendar.kindOf(MONDAY)).isEqualTo(TimetableKind.WEEKDAY);
    }

    @Test
    void 토요일과_일요일은_휴일표를_쓴다() {
        assertThat(calendar.kindOf(SATURDAY)).isEqualTo(TimetableKind.HOLIDAY);
        assertThat(calendar.kindOf(SUNDAY)).isEqualTo(TimetableKind.HOLIDAY);
    }

    @Test
    void 평일인_공휴일은_휴일표를_쓴다() {
        assertThat(calendar.kindOf(CHRISTMAS_FRIDAY)).isEqualTo(TimetableKind.HOLIDAY);
    }
}
