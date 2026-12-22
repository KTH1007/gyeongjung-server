package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.CollectResult;
import com.gyeongjung.collector.application.port.out.ApiCallLedger;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CollectorMetricsTest {

    // KST로는 2026-12-21 00:30이다. 오늘 호출 수가 UTC 날짜(12-20)가 아니라 KST 날짜를 읽는지 본다.
    private static final Instant NOW = Instant.parse("2026-12-20T15:30:00Z");
    private static final Instant FETCHED_AT = Instant.parse("2026-12-20T01:00:05.250Z");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FakeLedger ledger = new FakeLedger();
    private final CollectorMetrics metrics =
            new CollectorMetrics(registry, ledger, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void 시작하면_결과별_호출_수가_0으로_보인다() {
        // then
        assertThat(polls("success")).isZero();
        assertThat(polls("no_data")).isZero();
        assertThat(polls("failure")).isZero();
    }

    @Test
    void 위치를_받으면_success와_새_위치와_버린_행이_오른다() {
        // when
        metrics.recordPolled(new CollectResult(26, 20, 3), FETCHED_AT);

        // then
        assertThat(polls("success")).isEqualTo(1);
        assertThat(registry.get("collector.events.new").counter().count()).isEqualTo(20);
        assertThat(registry.get("collector.rows.skipped").counter().count()).isEqualTo(3);
        assertThat(lastSuccess()).isEqualTo(1797728405.25);
    }

    @Test
    void 빈_응답은_no_data로_세고_마지막_성공_시각은_바뀐다() {
        // when
        metrics.recordPolled(new CollectResult(0, 0, 0), FETCHED_AT);

        // then
        assertThat(polls("no_data")).isEqualTo(1);
        assertThat(polls("success")).isZero();
        assertThat(lastSuccess()).isEqualTo(1797728405.25);
    }

    @Test
    void 실패는_failure로_세고_마지막_성공_시각은_그대로다() {
        // given
        metrics.recordPolled(new CollectResult(26, 20, 0), FETCHED_AT);

        // when
        metrics.recordFailed();

        // then
        assertThat(polls("failure")).isEqualTo(1);
        assertThat(lastSuccess()).isEqualTo(1797728405.25);
    }

    @Test
    void 첫_성공_전에는_마지막_성공_시각이_NaN이다() {
        // then
        assertThat(lastSuccess()).isNaN();
    }

    @Test
    void 오늘_호출_수는_장부의_KST_오늘_값이다() {
        // given
        ledger.calls.put(LocalDate.parse("2026-12-20"), 900);
        ledger.calls.put(LocalDate.parse("2026-12-21"), 3);

        // then
        assertThat(callsToday()).isEqualTo(3);
    }

    @Test
    void 장부를_못_읽으면_오늘_호출_수는_NaN이다() {
        // given
        ledger.failing = true;

        // then
        assertThat(callsToday()).isNaN();
    }

    private double polls(String result) {
        return registry.get("collector.poll").tag("result", result).counter().count();
    }

    private double lastSuccess() {
        return registry.get("collector.last.success.timestamp").gauge().value();
    }

    private double callsToday() {
        return registry.get("collector.api.calls.today").gauge().value();
    }

    private static final class FakeLedger implements ApiCallLedger {
        private final Map<LocalDate, Integer> calls = new HashMap<>();
        private boolean failing;

        @Override
        public boolean tryIncrement(LocalDate kstDate, int limit, Instant now) {
            throw new UnsupportedOperationException("지표는 장부를 읽기만 한다");
        }

        @Override
        public int callsOn(LocalDate kstDate) {
            if (failing) {
                throw new IllegalStateException("DB 연결 실패");
            }
            return calls.getOrDefault(kstDate, 0);
        }
    }
}
