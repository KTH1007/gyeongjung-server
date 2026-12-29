package com.gyeongjung.schedule;

import java.util.Optional;

public interface Timetable {

    // trainNo는 서울 실시간 API의 번호다(5153). 시간표에 없는 열차(71xx, 26xx)는 비어 있다.
    Optional<ScheduledStop> find(TimetableKind kind, String trainNo, String stationCode);
}
