package com.gyeongjung.passage.application;

import com.gyeongjung.collector.LoggedPosition;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.PositionLog;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.passage.application.port.out.PassageStore;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

@Slf4j
@RequiredArgsConstructor
public class RecordPassagesUseCase {

    private static final int PAGE_SIZE = 1_000;
    // 두 수집이 겹치면 작은 번호가 더 늦게 저장될 수 있어서, 이미 읽은 번호도 조금 앞에서부터 다시 읽는다.
    // 200개가 쌓이는 데 운영에서 가장 빨라도 9분이 걸렸다. 저장 하나가 그보다 오래 커밋되지 않으면 놓친다.
    // PAGE_SIZE보다 작아야 읽을 때마다 앞으로 나아간다.
    private static final int OVERLAP = 200;

    private final PositionLog positionLog;
    private final StationLine line;
    private final ServiceCalendar calendar;
    private final ScheduledArrivals scheduledArrivals;
    private final PassageStore store;
    private final TransactionOperations transactions;
    private final Clock clock;

    public void recordNew() {
        boolean more = true;
        // 밀린 것이 많으면 오래 걸리므로, 서버가 꺼질 때는 한 쪽만 마치고 멈춘다.
        while (more && !Thread.currentThread().isInterrupted()) {
            more = recordPage();
        }
    }

    private boolean recordPage() {
        long lastEventId = store.lastEventId();
        List<LoggedPosition> page =
                positionLog.after(Math.max(0, lastEventId - OVERLAP), PAGE_SIZE);
        if (page.isEmpty()) {
            return false;
        }
        List<Passage> passages = new ArrayList<>();
        for (LoggedPosition position : page) {
            Optional<Station> station = line.findBySeoulId(position.event().stationId());
            if (station.isPresent()) {
                passages.add(toPassage(position.event(), station.get()));
            } else if (position.id() > lastEventId) {
                log.warn("역 표에 없는 역이라 통과로 기록하지 않았다: {}", position.event());
            }
        }
        List<Passage> scheduled = scheduledArrivals.fill(passages);
        Instant now = clock.instant();
        transactions.executeWithoutResult(status -> {
            store.merge(scheduled, now);
            store.advanceTo(page.getLast().id(), now);
        });
        return page.size() == PAGE_SIZE;
    }

    private Passage toPassage(PositionEvent event, Station station) {
        Instant seenAt = event.receivedAt();
        LocalDate serviceDate = calendar.serviceDate(seenAt);
        if (event.status() == TrainStatus.ENTERING) {
            return new Passage(serviceDate, event.trainNo(), station.code(), null, seenAt, null);
        }
        return new Passage(serviceDate, event.trainNo(), station.code(), null, null, seenAt);
    }
}
