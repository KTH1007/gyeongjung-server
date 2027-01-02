package com.gyeongjung.passage.infrastructure;

import com.gyeongjung.passage.application.Passage;
import com.gyeongjung.passage.application.port.out.PassageStore;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

@RequiredArgsConstructor
class JdbcPassageStore implements PassageStore {

    // least는 한쪽이 null이면 null이라서, 없는 쪽을 상대 값으로 채워 비교한다.
    private static final String MERGE =
            """
            insert into passage (
                service_date, train_no, station_code, scheduled_at, entered_at, arrived_at,
                created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?) as seen
            on duplicate key update
                scheduled_at = coalesce(passage.scheduled_at, seen.scheduled_at),
                entered_at = least(
                    coalesce(passage.entered_at, seen.entered_at),
                    coalesce(seen.entered_at, passage.entered_at)),
                arrived_at = least(
                    coalesce(passage.arrived_at, seen.arrived_at),
                    coalesce(seen.arrived_at, passage.arrived_at)),
                updated_at = seen.updated_at
            """;
    private static final String LAST_EVENT_ID =
            "select coalesce(max(last_event_id), 0) from passage_progress";
    private static final String ADVANCE =
            """
            insert into passage_progress (id, last_event_id, created_at, updated_at)
            values (1, ?, ?, ?) as reached
            on duplicate key update
                last_event_id = greatest(passage_progress.last_event_id, reached.last_event_id),
                updated_at = reached.updated_at
            """;

    // 배포 중에 두 worker가 겹치면 서로 다른 순서로 잠가 교착이 나므로, 늘 유니크 키 순서로 저장한다.
    private static final Comparator<Passage> KEY_ORDER =
            Comparator.comparing(Passage::serviceDate)
                    .thenComparing(Passage::trainNo)
                    .thenComparing(Passage::stationCode);

    private final JdbcTemplate jdbc;

    @Override
    public void merge(List<Passage> passages, Instant now) {
        LocalDateTime utcNow = utc(now);
        List<Object[]> values = new ArrayList<>();
        for (Passage passage : passages.stream().sorted(KEY_ORDER).toList()) {
            values.add(
                    new Object[] {
                        passage.serviceDate(),
                        passage.trainNo(),
                        passage.stationCode(),
                        utc(passage.scheduledAt()),
                        utc(passage.enteredAt()),
                        utc(passage.arrivedAt()),
                        utcNow,
                        utcNow
                    });
        }
        jdbc.batchUpdate(MERGE, values);
    }

    @Override
    public long lastEventId() {
        return jdbc.queryForObject(LAST_EVENT_ID, Long.class);
    }

    @Override
    public void advanceTo(long eventId, Instant now) {
        LocalDateTime utcNow = utc(now);
        jdbc.update(ADVANCE, eventId, utcNow, utcNow);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
