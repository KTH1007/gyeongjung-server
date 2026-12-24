package com.gyeongjung.collector;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

// 다른 모듈이 수집한 위치를 읽는 창구. 서울 API는 부르지 않고 저장된 것만 본다.
public interface RecentPositions {

    // 기준 시각 이후에 받아 온 위치 중 열차마다 가장 최근 것 하나
    List<PositionEvent> latestPerTrain(Instant since);

    // 새 위치가 없던 차례도 수집에 성공했으면 포함한다.
    Optional<Instant> lastCollectedAt();
}
