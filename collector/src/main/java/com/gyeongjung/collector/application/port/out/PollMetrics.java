package com.gyeongjung.collector.application.port.out;

import com.gyeongjung.collector.application.CollectResult;

// 수집 결과를 지표로 남기는 창구. 애플리케이션이 Micrometer를 모르게 둔다.
public interface PollMetrics {

    void recordPolled(CollectResult result);

    void recordFailed();
}
