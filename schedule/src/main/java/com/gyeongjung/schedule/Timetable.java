package com.gyeongjung.schedule;

import java.util.Collection;
import java.util.Map;

public interface Timetable {

    // trainNo는 서울 실시간 API의 번호다(5153). 시간표에 없는 열차(71xx)는 결과에 없다.
    Map<TrainStop, ScheduledStop> findStops(TimetableKind kind, Collection<String> trainNos);
}
