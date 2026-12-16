package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.core.io.Resource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 로컬과 시험이 실제 서울 API를 부르지 않도록, 저장해 둔 응답을 돌려가며 준다.
public class ReplayPositionSource implements PositionSource {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final List<JsonNode> snapshots;
    private final Clock clock;
    private final AtomicInteger next = new AtomicInteger();

    public ReplayPositionSource(Resource recording, Clock clock) {
        this.snapshots = read(recording);
        this.clock = clock;
    }

    @Override
    public PositionSnapshot fetch() {
        int index = Math.floorMod(next.getAndIncrement(), snapshots.size());
        JsonNode rows = snapshots.get(index).path("rows");
        List<PositionEvent> events =
                rows.values().stream()
                        .map(SeoulPositionRow::toEvent)
                        .flatMap(Optional::stream)
                        .toList();
        return new PositionSnapshot(clock.instant(), events, rows.size() - events.size());
    }

    private static List<JsonNode> read(Resource recording) {
        try (BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(
                                recording.getInputStream(), StandardCharsets.UTF_8))) {
            List<JsonNode> snapshots =
                    reader.lines().filter(line -> !line.isBlank()).map(JSON::readTree).toList();
            if (snapshots.isEmpty()) {
                throw new IllegalArgumentException("재생할 스냅샷이 없다: " + recording.getDescription());
            }
            return snapshots;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
