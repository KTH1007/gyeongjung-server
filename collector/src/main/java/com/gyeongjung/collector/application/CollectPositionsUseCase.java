package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionEventStore;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;

@RequiredArgsConstructor
public class CollectPositionsUseCase {

    private final PositionSource source;
    private final PositionEventStore store;
    private final ApplicationEventPublisher events;

    public CollectResult collectOnce() {
        PositionSnapshot snapshot = source.fetch();
        List<PositionEvent> stored = store.saveNewOnly(snapshot.events(), snapshot.fetchedAt());
        if (!stored.isEmpty()) {
            events.publishEvent(new PositionCollected(snapshot.fetchedAt(), stored));
        }
        return new CollectResult(snapshot.events().size(), stored.size(), snapshot.skippedRows());
    }
}
