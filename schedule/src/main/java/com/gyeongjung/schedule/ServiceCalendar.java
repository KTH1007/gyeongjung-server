package com.gyeongjung.schedule;

import com.gyeongjung.shared.AppTimeZone;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

public final class ServiceCalendar {

    // 막차는 자정을 넘겨 도착하지만 시간표에서는 전날 열차다. 운행이 없는 새벽 4시에 날짜를 바꾼다.
    private static final int DAY_START_HOUR = 4;
    private static final int SECONDS_PER_DAY = 86_400;

    private final Holidays holidays;

    public ServiceCalendar(Holidays holidays) {
        this.holidays = holidays;
    }

    public LocalDate serviceDate(Instant time) {
        return AppTimeZone.inKst(time).minusHours(DAY_START_HOUR).toLocalDate();
    }

    // 00:17은 전날 운행일의 24:17이다.
    public static int secondsOfServiceDay(LocalTime time) {
        if (time.getHour() < DAY_START_HOUR) {
            return time.toSecondOfDay() + SECONDS_PER_DAY;
        }
        return time.toSecondOfDay();
    }

    public static Instant instantOf(LocalDate serviceDate, int secondsOfServiceDay) {
        return serviceDate
                .atStartOfDay(AppTimeZone.KST)
                .plusSeconds(secondsOfServiceDay)
                .toInstant();
    }

    public TimetableKind kindOf(LocalDate serviceDate) {
        if (isWeekend(serviceDate) || holidays.contains(serviceDate)) {
            return TimetableKind.HOLIDAY;
        }
        return TimetableKind.WEEKDAY;
    }

    private static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }
}
