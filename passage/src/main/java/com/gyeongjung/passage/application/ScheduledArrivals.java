package com.gyeongjung.passage.application;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.Timetable;
import com.gyeongjung.schedule.TrainStop;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;

// 통과를 기록할 때 채워 둔다. 읽을 때 시간표와 맞추면 시간표가 바뀐 뒤 지난 날의 판정도 바뀐다.
@RequiredArgsConstructor
public class ScheduledArrivals {

    // 문산과 임진강을 오가는 열차다. KRIC이 홀수와 짝수를 반대로 적어서 그대로 비교하면 15~25분 어긋난다.
    private static final String IMJINGANG_SHUTTLE = "26";

    private final ServiceCalendar calendar;
    private final Timetable timetable;

    List<Passage> fill(List<Passage> passages) {
        Map<LocalDate, List<Passage>> byDate =
                passages.stream().collect(Collectors.groupingBy(Passage::serviceDate));
        List<Passage> filled = new ArrayList<>();
        for (Map.Entry<LocalDate, List<Passage>> day : byDate.entrySet()) {
            filled.addAll(fillDay(day.getKey(), day.getValue()));
        }
        return filled;
    }

    private List<Passage> fillDay(LocalDate serviceDate, List<Passage> passages) {
        Set<String> trainNos = new HashSet<>();
        for (Passage passage : passages) {
            trainNos.add(passage.trainNo());
        }
        Map<TrainStop, ScheduledStop> stops =
                timetable.findStops(calendar.kindOf(serviceDate), trainNos);
        List<Passage> filled = new ArrayList<>();
        for (Passage passage : passages) {
            ScheduledStop stop = stops.get(new TrainStop(passage.trainNo(), passage.stationCode()));
            filled.add(passage.withScheduledAt(arrivalOf(passage, stop)));
        }
        return filled;
    }

    private static Instant arrivalOf(Passage passage, ScheduledStop stop) {
        if (stop == null || passage.trainNo().startsWith(IMJINGANG_SHUTTLE)) {
            return null;
        }
        // 시발역에는 도착 시각이 없다. 거기서 본 시각은 들어와서 기다리기 시작한 때라 출발 시각과 비교할 수 없다.
        if (stop.arrivalSeconds() == null) {
            return null;
        }
        return ServiceCalendar.instantOf(passage.serviceDate(), stop.arrivalSeconds());
    }
}
