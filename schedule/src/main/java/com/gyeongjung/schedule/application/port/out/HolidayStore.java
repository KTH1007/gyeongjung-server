package com.gyeongjung.schedule.application.port.out;

import com.gyeongjung.schedule.application.Holiday;
import java.time.Instant;
import java.util.List;

public interface HolidayStore {

    // 임시공휴일은 특일 API보다 사람이 먼저 알 수 있어서, 사람이 넣은 행은 고치지 않는다.
    void saveAll(List<Holiday> holidays, Instant now);
}
