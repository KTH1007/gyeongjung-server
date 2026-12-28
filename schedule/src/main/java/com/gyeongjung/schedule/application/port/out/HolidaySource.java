package com.gyeongjung.schedule.application.port.out;

import com.gyeongjung.schedule.application.Holiday;
import java.time.YearMonth;
import java.util.List;

public interface HolidaySource {

    List<Holiday> fetch(YearMonth month);
}
