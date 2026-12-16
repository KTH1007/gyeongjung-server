package com.gyeongjung.collector.application.port.out;

import com.gyeongjung.collector.PositionEvent;
import java.time.Instant;
import java.util.List;

public interface PositionEventStore {

    // 유니크 키가 이미 있는 위치는 건너뛰고, 실제로 저장한 것만 돌려준다.
    List<PositionEvent> saveNewOnly(List<PositionEvent> events, Instant polledAt);
}
