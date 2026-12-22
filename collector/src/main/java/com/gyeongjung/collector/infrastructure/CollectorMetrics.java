package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.CollectResult;
import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import com.gyeongjung.collector.application.port.out.PollMetrics;
import com.gyeongjung.shared.AppTimeZone;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public final class CollectorMetrics implements PollMetrics {

    private static final double MILLIS_PER_SECOND = 1000.0;

    private final Counter success;
    private final Counter noData;
    private final Counter failure;
    private final Counter eventsNew;
    private final Counter rowsSkipped;
    private final ApiCallLedger ledger;
    private final Clock clock;
    // 0이면 "아주 오래전에 성공"으로 읽혀 기동 직후 알림이 잘못 울릴 수 있어 첫 성공 전에는 NaN으로 둔다.
    private volatile double lastSuccessSeconds = Double.NaN;
    // 지표를 읽을 때 조회하면 DB가 멈춘 동안 worker 지표가 통째로 사라져서, 서울을 부를 때 읽어 둔다.
    private volatile DailyCalls dailyCalls;

    public CollectorMetrics(MeterRegistry registry, ApiCallLedger ledger, Clock clock) {
        this.ledger = ledger;
        this.clock = clock;
        // 첫 실패 전에도 failure 줄이 있어야 rate()와 알림 식이 비지 않아서 세 결과를 미리 만든다.
        this.success = pollCounter(registry, "success");
        this.noData = pollCounter(registry, "no_data");
        this.failure = pollCounter(registry, "failure");
        this.eventsNew =
                Counter.builder("collector.events.new")
                        .description("새로 저장한 위치 수")
                        .register(registry);
        this.rowsSkipped =
                Counter.builder("collector.rows.skipped")
                        .description("해석하지 못해 버린 행 수")
                        .register(registry);
        Gauge.builder(
                        "collector.last.success.timestamp",
                        this,
                        metrics -> metrics.lastSuccessSeconds)
                .baseUnit("seconds")
                .description("마지막으로 응답을 받은 시각")
                .register(registry);
        Gauge.builder("collector.api.calls.today", this, CollectorMetrics::callsToday)
                .description("KST 오늘 서울 API 호출 수(장부 값)")
                .register(registry);
    }

    @Override
    public void recordPolled(CollectResult result, Instant fetchedAt) {
        if (result.fetched() == 0) {
            noData.increment();
        } else {
            success.increment();
        }
        eventsNew.increment(result.stored());
        rowsSkipped.increment(result.skipped());
        lastSuccessSeconds = fetchedAt.toEpochMilli() / MILLIS_PER_SECOND;
        readDailyCalls();
    }

    @Override
    public void recordFailed() {
        failure.increment();
        readDailyCalls();
    }

    private void readDailyCalls() {
        LocalDate today = kstToday();
        try {
            dailyCalls = new DailyCalls(today, ledger.callsOn(today));
        } catch (RuntimeException e) {
            // 지표 때문에 수집이 실패로 끝나면 안 된다.
            dailyCalls = null;
            log.warn("오늘 호출 수를 읽지 못했다 ({})", e.toString());
        }
    }

    private double callsToday() {
        DailyCalls read = dailyCalls;
        if (read == null) {
            return Double.NaN;
        }
        if (!read.kstDate().equals(kstToday())) {
            return 0;
        }
        return read.calls();
    }

    private LocalDate kstToday() {
        return AppTimeZone.inKst(clock.instant()).toLocalDate();
    }

    private static Counter pollCounter(MeterRegistry registry, String result) {
        return Counter.builder("collector.poll")
                .tag("result", result)
                .description("서울 API를 부른 횟수(결과별)")
                .register(registry);
    }

    private record DailyCalls(LocalDate kstDate, int calls) {}
}
