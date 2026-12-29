package com.gyeongjung.schedule.application.port.out;

import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.TimetableRow;
import java.util.List;

public interface TimetableSource {

    // 시간표를 받지 못하면 빈 목록이 아니라 예외다. 빈 목록이면 저장된 시간표를 지우게 된다.
    List<TimetableRow> fetch(TimetableKind kind, String stationCode);
}
