package com.gyeongjung.schedule.application.port.out;

import java.time.Instant;
import java.util.Optional;

public interface BatchHistory {

    Optional<Instant> lastSuccess(String batch);

    void recordSuccess(String batch, Instant at);
}
