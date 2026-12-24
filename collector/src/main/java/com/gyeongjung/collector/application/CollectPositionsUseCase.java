package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import com.gyeongjung.collector.application.port.out.PollMetrics;
import com.gyeongjung.collector.application.port.out.PositionEventStore;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

@RequiredArgsConstructor
public class CollectPositionsUseCase {

    private final PositionSource source;
    private final PositionEventStore store;
    private final ApiCallLedger ledger;
    private final ApplicationEventPublisher events;
    private final TransactionOperations transactions;
    private final PollMetrics metrics;

    public CollectResult collectOnce() {
        try {
            return collectAndRecord();
        } catch (RuntimeException e) {
            // 서울 실패와 저장 실패 모두 이번 호출의 실패로 센다. 원인 로그는 부르는 쪽이 남긴다.
            metrics.recordFailed();
            throw e;
        }
    }

    private CollectResult collectAndRecord() {
        // 서울 API를 부르는 동안 DB 연결을 쥐지 않도록 받아 오기는 트랜잭션 밖에서 한다.
        PositionSnapshot snapshot = source.fetch();
        List<PositionEvent> stored = transactions.execute(status -> saveAndPublish(snapshot));
        CollectResult result =
                new CollectResult(
                        snapshot.events().size(),
                        stored.size(),
                        snapshot.skippedRows(),
                        snapshot.fetchedAt());
        metrics.recordPolled(result);
        return result;
    }

    // 저장과 발행 기록을 함께 커밋해야 저장된 위치의 이벤트가 빠지지 않는다.
    private List<PositionEvent> saveAndPublish(PositionSnapshot snapshot) {
        Instant fetchedAt = snapshot.fetchedAt();
        List<PositionEvent> stored = store.saveNewOnly(snapshot.events(), fetchedAt);
        if (!stored.isEmpty()) {
            events.publishEvent(new PositionCollected(fetchedAt, stored));
        }
        ledger.recordSuccess(AppTimeZone.inKst(fetchedAt).toLocalDate(), fetchedAt);
        return stored;
    }
}
