package com.gyeongjung.collector.application.port.out;

import java.time.Instant;
import java.util.Optional;

public interface CollectionGapStore {

    void open(Instant startedAt, String reason);

    // 열린 갭이 없으면 아무것도 하지 않는다.
    void closeOpen(Instant endedAt);

    // 끊긴 채 꺼져 남은 열린 갭 중 가장 최근 것의 시작 시각
    Optional<Instant> latestOpenStart();

    // 마지막으로 위치를 받은 시각. 새 위치만 저장해서 변화가 없던 차례는 빠진다.
    Optional<Instant> lastCollectedAt();
}
