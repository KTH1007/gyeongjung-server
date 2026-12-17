package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionEventStore;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

@RequiredArgsConstructor
public class CollectPositionsUseCase {

    private final PositionSource source;
    private final PositionEventStore store;
    private final ApplicationEventPublisher events;
    private final TransactionOperations transactions;

    public CollectResult collectOnce() {
        // 서울 API를 부르는 동안 DB 연결을 쥐지 않도록 받아 오기는 트랜잭션 밖에서 한다.
        PositionSnapshot snapshot = source.fetch();
        List<PositionEvent> stored = transactions.execute(status -> saveAndPublish(snapshot));
        return new CollectResult(snapshot.events().size(), stored.size(), snapshot.skippedRows());
    }

    // 저장과 발행 기록을 함께 커밋해야 저장된 위치의 이벤트가 빠지지 않는다.
    private List<PositionEvent> saveAndPublish(PositionSnapshot snapshot) {
        List<PositionEvent> stored = store.saveNewOnly(snapshot.events(), snapshot.fetchedAt());
        if (!stored.isEmpty()) {
            events.publishEvent(new PositionCollected(snapshot.fetchedAt(), stored));
        }
        return stored;
    }
}
