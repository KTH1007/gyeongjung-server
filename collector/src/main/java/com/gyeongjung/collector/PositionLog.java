package com.gyeongjung.collector;

import java.util.List;

// 저장된 위치를 처음부터 차례로 읽는 창구. 어디까지 읽었는지는 부르는 쪽이 기억한다.
public interface PositionLog {

    // afterId보다 뒤에 저장된 위치를 저장된 순서로 최대 limit개
    List<LoggedPosition> after(long afterId, int limit);
}
