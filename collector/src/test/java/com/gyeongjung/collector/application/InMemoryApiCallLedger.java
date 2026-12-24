package com.gyeongjung.collector.application;

import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

class InMemoryApiCallLedger implements ApiCallLedger {

    private final Map<LocalDate, Integer> calls = new HashMap<>();
    private final Map<LocalDate, Instant> successes = new HashMap<>();

    void preset(LocalDate kstDate, int count) {
        calls.put(kstDate, count);
    }

    @Override
    public boolean tryIncrement(LocalDate kstDate, int limit, Instant now) {
        int current = callsOn(kstDate);
        if (current >= limit) {
            return false;
        }
        calls.put(kstDate, current + 1);
        return true;
    }

    @Override
    public int callsOn(LocalDate kstDate) {
        return calls.getOrDefault(kstDate, 0);
    }

    @Override
    public void recordSuccess(LocalDate kstDate, Instant at) {
        successes.put(kstDate, at);
    }

    Map<LocalDate, Instant> successes() {
        return successes;
    }
}
