package com.gyeongjung.collector.application.port.out;

import com.gyeongjung.collector.PositionEvent;
import java.time.Instant;
import java.util.List;

public interface PositionEventStore {

    // 발행할 이벤트를 정하려면 이번에 새로 저장된 것을 알아야 해서, 실제로 저장한 것만 돌려준다.
    List<PositionEvent> saveNewOnly(List<PositionEvent> events, Instant polledAt);
}
