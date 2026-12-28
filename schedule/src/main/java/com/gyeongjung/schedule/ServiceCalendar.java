package com.gyeongjung.schedule;

import com.gyeongjung.shared.AppTimeZone;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;

public final class ServiceCalendar {

    // 막차는 자정을 넘겨 도착하지만 시간표에서는 전날 열차다. 운행이 없는 새벽 4시에 날짜를 바꾼다.
    private static final int DAY_START_HOUR = 4;

    private final Holidays holidays;

    public ServiceCalendar(Holidays holidays) {
        this.holidays = holidays;
    }

    public LocalDate serviceDate(Instant time) {
        return AppTimeZone.inKst(time).minusHours(DAY_START_HOUR).toLocalDate();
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
