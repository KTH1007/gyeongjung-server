package com.gyeongjung.passage.application.port.out;

import com.gyeongjung.passage.application.Passage;
import java.time.Instant;
import java.util.List;

public interface PassageStore {

    // 이미 있는 통과면 예정 시각은 처음 것을, 진입과 도착은 더 이른 시각을 남긴다.
    void merge(List<Passage> passages, Instant now);

    // 통과 기록으로 옮긴 마지막 위치의 번호. 옮긴 적이 없으면 0이다.
    long lastEventId();

    // 지금보다 작은 번호를 주면 그대로 둔다.
    void advanceTo(long eventId, Instant now);
}
