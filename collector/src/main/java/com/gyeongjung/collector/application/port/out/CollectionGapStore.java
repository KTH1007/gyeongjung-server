package com.gyeongjung.collector.application.port.out;

import java.time.Instant;
import java.util.Optional;

public interface CollectionGapStore {

    // 커밋은 됐는데 응답을 못 받으면 같은 기록이 다시 온다. 시작 시각이 같은 갭이 이미 있으면 두지 않는다.
    void open(Instant startedAt, String reason);

    // 재시도가 잠금이 바뀐 뒤 다른 worker의 갭을 닫지 않게 시작 시각으로 고른다. 이미 닫혔으면 할 일을 끝낸 것이다.
    void close(Instant startedAt, Instant endedAt);

    // 이미 끝난 끊김을 열기와 닫기로 나누지 않고 한 번에 남긴다. 다시 와도 늘지 않는다.
    // 잠금이 넘어가는 사이 다른 worker가 같은 끊김을 열어 뒀으면 그 갭을 닫는다.
    void recordClosed(Instant startedAt, Instant endedAt, String reason);

    // 끊긴 채 꺼져 남은 열린 갭 중 가장 최근 것의 시작 시각
    Optional<Instant> latestOpenStart();

    // 마지막으로 수집에 성공한 시각. 새 위치가 없던 차례도 센다.
    // 잠금을 얻은 뒤 저장한 위치까지 보면 재조정을 다시 할 때 꺼져 있던 구간이 가려진다.
    Optional<Instant> lastCollectedBefore(Instant before);
}
