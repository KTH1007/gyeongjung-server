package com.gyeongjung.collector.application.port.out;

import java.time.Instant;
import java.time.LocalDate;

public interface ApiCallLedger {

    // 한도에 닿았으면 올리지 않는다. 거절된 시도까지 세면 장부가 실제 호출 수와 달라진다.
    boolean tryIncrement(LocalDate kstDate, int limit, Instant now);

    int callsOn(LocalDate kstDate);

    void recordSuccess(LocalDate kstDate, Instant at);
}
