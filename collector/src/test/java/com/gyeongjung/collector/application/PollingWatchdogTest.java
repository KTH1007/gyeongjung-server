package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PollingWatchdogTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    private final List<OpsAlert> alerts = new ArrayList<>();
    private int terminations;
    private final PollingWatchdog watchdog = new PollingWatchdog(alerts::add, () -> terminations++);

    @Test
    void 차례가_제때_끝나면_조용하다() {
        // given
        watchdog.beat(kst(10, 0, 0));

        // when
        watchdog.check(kst(10, 4, 30));

        // then
        assertThat(alerts).isEmpty();
        assertThat(terminations).isZero();
    }

    @Test
    void 다섯_분_넘게_차례가_끝나지_않으면_한_번_알린다() {
        // given
        watchdog.beat(kst(10, 0, 0));

        // when
        watchdog.check(kst(10, 5, 30));
        watchdog.check(kst(10, 6, 0));

        // then
        assertThat(alerts)
                .singleElement()
                .satisfies(alert -> {
                    assertThat(alert.severity()).isEqualTo(Severity.WARN);
                    assertThat(alert.title()).isEqualTo("폴링 멈춤");
                    assertThat(alert.detail()).isEqualTo("10:00:00부터 5분째 차례가 끝나지 않음");
                });
    }

    @Test
    void 십_분이_넘으면_한_번_알리고_종료를_요청한다() {
        // given
        watchdog.beat(kst(10, 0, 0));

        // when
        watchdog.check(kst(10, 10, 30));
        watchdog.check(kst(10, 11, 0));

        // then
        assertThat(terminations).isEqualTo(1);
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("폴링 멈춤, 재시작");
    }

    @Test
    void 멈췄다가_다시_돌면_재개를_알린다() {
        // given
        watchdog.beat(kst(10, 0, 0));
        watchdog.check(kst(10, 6, 0));
        watchdog.beat(kst(10, 7, 0));

        // when
        watchdog.check(kst(10, 7, 30));

        // then
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("폴링 멈춤", "폴링 재개");
    }

    @Test
    void 운행_시간_밖에는_조용하다() {
        // given
        watchdog.beat(kst(0, 59, 0));

        // when
        watchdog.check(kst(3, 0, 0));

        // then
        assertThat(alerts).isEmpty();
        assertThat(terminations).isZero();
    }

    @Test
    void 밤을_지나면_05시30분부터_센다() {
        // given
        watchdog.beat(kst(0, 59, 0));
        watchdog.check(kst(5, 34, 0));
        assertThat(alerts).isEmpty();

        // when
        watchdog.check(kst(5, 35, 30));

        // then
        assertThat(alerts)
                .singleElement()
                .satisfies(
                        alert -> assertThat(alert.detail()).isEqualTo("05:30:00부터 5분째 차례가 끝나지 않음"));
    }

    @Test
    void 한_번도_차례가_끝나지_않았으면_처음_확인한_때부터_센다() {
        // given
        watchdog.check(kst(10, 0, 0));

        // when
        watchdog.check(kst(10, 5, 30));

        // then
        // 첫 차례가 걸려 박동이 한 번도 없어도 잡는다.
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("폴링 멈춤");
    }

    private static Instant kst(int hour, int minute, int second) {
        return DAY.atTime(hour, minute, second).atZone(AppTimeZone.KST).toInstant();
    }
}
