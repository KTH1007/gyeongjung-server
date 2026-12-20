package com.gyeongjung.collector.application.port.out;

import java.time.Instant;
import java.util.Optional;

public interface CollectionGapStore {

    void open(Instant startedAt, String reason);

    // 재시도가 잠금이 바뀐 뒤 다른 worker의 갭을 닫지 않게 시작 시각으로 고른다. 이미 닫혔으면 할 일을 끝낸 것이다.
    void close(Instant startedAt, Instant endedAt);

    // 끊긴 채 꺼져 남은 열린 갭 중 가장 최근 것의 시작 시각
    Optional<Instant> latestOpenStart();

    // 마지막으로 위치를 받은 시각. 새 위치만 저장해서 변화가 없던 차례는 빠진다.
    // 잠금을 얻은 뒤 저장한 위치까지 보면 재조정을 다시 할 때 꺼져 있던 구간이 가려진다.
    Optional<Instant> lastCollectedBefore(Instant before);
}
