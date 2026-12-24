package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.CollectionGapStore;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GapTrackerTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 18);

    private final FakeGapStore store = new FakeGapStore();
    private final List<OpsAlert> alerts = new ArrayList<>();
    private final GapTracker tracker = new GapTracker(store, alerts::add, new PollingSchedule());

    @Test
    void 끊김이_5분을_넘으면_갭을_열고_한_번만_알린다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));

        // when
        tracker.onFailure(kst(10, 1, 30), "TRANSPORT");
        tracker.onFailure(kst(10, 3, 0), "TRANSPORT");
        tracker.onFailure(kst(10, 4, 30), "TRANSPORT");
        tracker.onFailure(kst(10, 6, 0), "TRANSPORT");
        tracker.onFailure(kst(10, 7, 30), "TRANSPORT");

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(10, 0, 0), "TRANSPORT"));
        assertThat(alerts)
                .singleElement()
                .satisfies(alert -> {
                    assertThat(alert.severity()).isEqualTo(Severity.WARN);
                    assertThat(alert.title()).isEqualTo("수집 끊김");
                    assertThat(alert.detail()).isEqualTo("10:00:00부터 6분째 (원인 TRANSPORT)");
                });
    }

    @Test
    void 딱_5분이면_아직_끊김이_아니다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));

        // when
        tracker.onFailure(kst(10, 5, 0), "TRANSPORT");

        // then
        assertThat(store.opened).isEmpty();
        assertThat(alerts).isEmpty();
    }

    @Test
    void 실패가_5분을_넘기_전에_회복해도_성공_사이가_5분을_넘으면_지난_끊김으로_남긴다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));
        tracker.onFailure(kst(10, 5, 0), "TRANSPORT");

        // when
        tracker.onSuccess(kst(10, 6, 30));

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(10, 0, 0), "TRANSPORT"));
        assertThat(store.closed).containsExactly(kst(10, 6, 30));
        assertThat(alerts)
                .singleElement()
                .satisfies(alert -> {
                    assertThat(alert.severity()).isEqualTo(Severity.INFO);
                    assertThat(alert.title()).isEqualTo("지난 수집 끊김");
                    assertThat(alert.detail()).isEqualTo("10:00:00 ~ 10:06:30 (6분, 원인 TRANSPORT)");
                });
    }

    // 열기와 닫기로 나눠 쓰면 그 사이에 죽었을 때 열린 갭이 남아, 다시 뜬 시각까지 끊긴 것으로 늘어난다.
    @Test
    void 지난_끊김은_열린_상태를_거치지_않고_한_번에_기록한다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));
        tracker.onFailure(kst(10, 5, 0), "TRANSPORT");

        // when
        tracker.onSuccess(kst(10, 6, 30));

        // then
        assertThat(store.recordedClosed).containsExactly(kst(10, 0, 0));
    }

    @Test
    void 회복하면_갭을_닫고_복구를_한_번_알린다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));
        tracker.onFailure(kst(10, 6, 0), "API_ERROR");

        // when
        tracker.onSuccess(kst(10, 9, 0));
        tracker.onSuccess(kst(10, 10, 30));

        // then
        assertThat(store.closed).containsExactly(kst(10, 9, 0));
        assertThat(alerts).hasSize(2);
        assertThat(alerts.getLast())
                .satisfies(alert -> {
                    assertThat(alert.severity()).isEqualTo(Severity.INFO);
                    assertThat(alert.title()).isEqualTo("수집 복구");
                    assertThat(alert.detail()).isEqualTo("10:00:00 ~ 10:09:00 (9분)");
                });
    }

    @Test
    void 운행이_끝난_밤은_끊김으로_세지_않는다() {
        // given
        tracker.onSuccess(kst(0, 58, 30));

        // when
        tracker.onFailure(kst(5, 0, 0), "TRANSPORT");
        tracker.onFailure(kst(5, 6, 0), "TRANSPORT");

        // then
        // 마지막 성공(00:58:30)이 아니라 운행을 다시 시작한 05:00부터 센다.
        assertThat(store.opened).containsExactly(new Opened(kst(5, 0, 0), "TRANSPORT"));
    }

    @Test
    void 밤을_넘겨_회복하면_운행이_끝난_01시에_닫는다() {
        // given
        tracker.onSuccess(kst(0, 50, 0));
        tracker.onFailure(kst(0, 56, 0), "TRANSPORT");

        // when
        tracker.onSuccess(kst(5, 0, 0));

        // then
        assertThat(store.closed).containsExactly(kst(1, 0, 0));
    }

    @Test
    void 밤을_넘겨서도_끊겨_있으면_05시부터_새_갭으로_센다() {
        // given
        tracker.onSuccess(kst(0, 50, 0));
        tracker.onFailure(kst(0, 56, 0), "TRANSPORT");

        // when
        tracker.onFailure(kst(5, 0, 0), "TRANSPORT");
        tracker.onFailure(kst(5, 6, 0), "TRANSPORT");

        // then
        assertThat(store.closed).containsExactly(kst(1, 0, 0));
        assertThat(store.opened)
                .containsExactly(
                        new Opened(kst(0, 50, 0), "TRANSPORT"),
                        new Opened(kst(5, 0, 0), "TRANSPORT"));
        assertThat(alerts)
                .extracting(OpsAlert::title)
                .containsExactly("수집 끊김", "운행 종료로 끊김 마감", "수집 끊김");
    }

    @Test
    void 성공한_적이_없으면_첫_실패부터_센다() {
        // when
        tracker.onFailure(kst(10, 0, 0), "TRANSPORT");
        tracker.onFailure(kst(10, 6, 0), "TRANSPORT");

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(10, 0, 0), "TRANSPORT"));
    }

    @Test
    void 갭_기록이_실패하면_알림은_한_번만_보내고_다음_차례에_다시_기록한다() {
        // given
        store.failOnOpen = true;
        tracker.onSuccess(kst(10, 0, 0));
        assertThatThrownBy(() -> tracker.onFailure(kst(10, 6, 0), "TRANSPORT"))
                .isInstanceOf(IllegalStateException.class);

        // when
        store.failOnOpen = false;
        tracker.onFailure(kst(10, 7, 30), "TRANSPORT");

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(10, 0, 0), "TRANSPORT"));
        assertThat(alerts).hasSize(1);
    }

    @Test
    void 복구_기록이_실패하면_다음_차례에_다시_닫는다() {
        // given
        tracker.onSuccess(kst(10, 0, 0));
        tracker.onFailure(kst(10, 6, 0), "TRANSPORT");
        store.failOnClose = true;
        assertThatThrownBy(() -> tracker.onSuccess(kst(10, 9, 0)))
                .isInstanceOf(IllegalStateException.class);

        // when
        store.failOnClose = false;
        tracker.onSuccess(kst(10, 10, 30));

        // then
        assertThat(store.closed).containsExactly(kst(10, 9, 0));
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("수집 끊김", "수집 복구");
    }

    @Test
    void 마지막_수집이_5분_넘게_지난_뒤_다시_뜨면_갭을_열고_알린다() {
        // given
        store.lastCollectedAt = Optional.of(kst(10, 0, 0));

        // when
        tracker.reconcile(kst(10, 7, 0));

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(10, 0, 0), "RESTART"));
        assertThat(alerts)
                .singleElement()
                .satisfies(alert ->
                        assertThat(alert.detail()).isEqualTo("10:00:00부터 7분째 (원인 RESTART)"));
    }

    @Test
    void 다섯_분_안에_다시_뜨면_갭이_없다() {
        // given
        store.lastCollectedAt = Optional.of(kst(10, 0, 0));

        // when
        tracker.reconcile(kst(10, 4, 0));

        // then
        assertThat(store.opened).isEmpty();
        assertThat(alerts).isEmpty();
    }

    @Test
    void 운행이_끝난_뒤_내렸다가_밤에_뜨면_끊김이_아니다() {
        // given
        store.lastCollectedAt = Optional.of(kst(0, 58, 30));

        // when
        tracker.reconcile(kst(3, 0, 0));

        // then
        // 00:58:30부터 운행이 끝난 01:00까지 1분 30초뿐이다.
        assertThat(store.opened).isEmpty();
    }

    @Test
    void 운행_중에_죽고_밤에_뜨면_01시까지를_갭으로_닫는다() {
        // given
        store.lastCollectedAt = Optional.of(kst(23, 0, 0).minus(Duration.ofDays(1)));
        tracker.reconcile(kst(3, 0, 0));

        // when
        tracker.onSuccess(kst(5, 0, 0));

        // then
        assertThat(store.opened)
                .containsExactly(new Opened(kst(23, 0, 0).minus(Duration.ofDays(1)), "RESTART"));
        assertThat(store.closed).containsExactly(kst(1, 0, 0));
    }

    @Test
    void 재조정의_기록만_실패했으면_다시_불러도_같은_갭을_또_만들지_않는다() {
        // given
        store.lastCollectedAt = Optional.of(kst(23, 0, 0).minus(Duration.ofDays(1)));
        store.failOnClose = true;
        assertThatThrownBy(() -> tracker.reconcile(kst(5, 1, 0)))
                .isInstanceOf(IllegalStateException.class);

        // when
        store.failOnClose = false;
        tracker.reconcile(kst(5, 1, 0));

        // then
        assertThat(store.opened)
                .containsExactly(new Opened(kst(23, 0, 0).minus(Duration.ofDays(1)), "RESTART"));
        assertThat(store.closed).containsExactly(kst(1, 0, 0));
        assertThat(alerts).hasSize(1);
    }

    @Test
    void 마지막_수집이_운행이_끝난_뒤에_찍혔으면_다음_05시부터_센다() {
        // given
        // 00:59:59에 시작한 차례의 응답이 01:00 뒤에 와서 수집 시각이 밤에 찍혔다.
        store.lastCollectedAt = Optional.of(kst(1, 0, 1));

        // when
        tracker.reconcile(kst(5, 10, 0));

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(5, 0, 0), "RESTART"));
    }

    @Test
    void 잠금을_다시_얻고_재조정이_실패해도_잠금이_없던_동안을_끊김으로_세지_않는다() {
        // given
        // 10:00까지 수집하다 잠금을 잃었고, 그동안 다른 worker가 수집했다.
        tracker.onSuccess(kst(10, 0, 0));
        store.failOnLatestOpen = true;
        assertThatThrownBy(() -> tracker.reconcile(kst(10, 30, 0)))
                .isInstanceOf(IllegalStateException.class);

        // when
        tracker.onSuccess(kst(10, 30, 0));

        // then
        assertThat(store.opened).isEmpty();
        assertThat(alerts).isEmpty();
    }

    @Test
    void 이어받은_갭이_밤을_넘기면_아침_구간도_재시작_원인으로_남긴다() {
        // given
        store.latestOpenStart = Optional.of(kst(23, 0, 0).minus(Duration.ofDays(1)));
        tracker.reconcile(kst(10, 0, 0));

        // when
        tracker.onSuccess(kst(10, 0, 0));

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(5, 0, 0), "RESTART"));
        assertThat(store.closed).containsExactly(kst(1, 0, 0), kst(10, 0, 0));
    }

    @Test
    void 밤_앞_구간은_그_구간에서_난_실패의_원인으로_남긴다() {
        // given
        tracker.onSuccess(kst(0, 54, 0));
        tracker.onFailure(kst(0, 58, 30), "TRANSPORT");

        // when
        tracker.onFailure(kst(5, 0, 0), "API_ERROR");

        // then
        assertThat(store.opened).containsExactly(new Opened(kst(0, 54, 0), "TRANSPORT"));
    }

    @Test
    void 운행_중에_죽고_다음_날_아침에_뜨면_밤_앞_구간을_남긴다() {
        // given
        store.lastCollectedAt = Optional.of(kst(23, 0, 0).minus(Duration.ofDays(1)));

        // when
        tracker.reconcile(kst(5, 1, 0));

        // then
        assertThat(store.opened)
                .containsExactly(new Opened(kst(23, 0, 0).minus(Duration.ofDays(1)), "RESTART"));
        assertThat(store.closed).containsExactly(kst(1, 0, 0));
    }

    @Test
    void 여러_날_꺼져_있었으면_운행일마다_따로_남긴다() {
        // given
        store.lastCollectedAt = Optional.of(kst(23, 0, 0).minus(Duration.ofDays(2)));

        // when
        tracker.reconcile(kst(5, 1, 0));

        // then
        assertThat(store.opened)
                .containsExactly(
                        new Opened(kst(23, 0, 0).minus(Duration.ofDays(2)), "RESTART"),
                        new Opened(kst(5, 0, 0).minus(Duration.ofDays(1)), "RESTART"));
        assertThat(store.closed)
                .containsExactly(kst(1, 0, 0).minus(Duration.ofDays(1)), kst(1, 0, 0));
    }

    @Test
    void 끊긴_채_꺼졌으면_그_갭을_이어가고_다시_알리지_않는다() {
        // given
        store.latestOpenStart = Optional.of(kst(10, 0, 0));
        tracker.reconcile(kst(10, 20, 0));

        // when
        tracker.onSuccess(kst(10, 21, 0));

        // then
        assertThat(store.opened).isEmpty();
        assertThat(store.closed).containsExactly(kst(10, 21, 0));
        assertThat(alerts)
                .singleElement()
                .satisfies(
                        alert -> assertThat(alert.detail()).isEqualTo("10:00:00 ~ 10:21:00 (21분)"));
    }

    @Test
    void 수집한_적이_없으면_아무것도_하지_않는다() {
        // when
        tracker.reconcile(kst(10, 0, 0));

        // then
        assertThat(store.opened).isEmpty();
        assertThat(alerts).isEmpty();
    }

    private static Instant kst(int hour, int minute, int second) {
        return DAY.atTime(hour, minute, second).atZone(AppTimeZone.KST).toInstant();
    }

    private record Opened(Instant startedAt, String reason) {}

    private static final class FakeGapStore implements CollectionGapStore {

        private final List<Opened> opened = new ArrayList<>();
        private final List<Instant> closed = new ArrayList<>();
        private final List<Instant> recordedClosed = new ArrayList<>();
        // 열린 적 없는 갭을 닫으면 실제 저장소는 조용히 넘어가서, 시험에서는 바로 드러나게 던진다.
        private final Set<Instant> openStarts = new HashSet<>();
        private boolean failOnOpen;
        private boolean failOnClose;
        private boolean failOnLatestOpen;
        private Optional<Instant> latestOpenStart = Optional.empty();
        private Optional<Instant> lastCollectedAt = Optional.empty();

        @Override
        public void open(Instant startedAt, String reason) {
            if (failOnOpen) {
                throw new IllegalStateException("DB 장애");
            }
            opened.add(new Opened(startedAt, reason));
            openStarts.add(startedAt);
        }

        @Override
        public void close(Instant startedAt, Instant endedAt) {
            if (failOnClose) {
                throw new IllegalStateException("DB 장애");
            }
            boolean leftover = latestOpenStart.filter(startedAt::equals).isPresent();
            if (!openStarts.remove(startedAt) && !leftover) {
                throw new AssertionError("열린 적 없는 갭을 닫음: " + startedAt);
            }
            closed.add(endedAt);
        }

        @Override
        public void recordClosed(Instant startedAt, Instant endedAt, String reason) {
            if (failOnOpen || failOnClose) {
                throw new IllegalStateException("DB 장애");
            }
            recordedClosed.add(startedAt);
            opened.add(new Opened(startedAt, reason));
            closed.add(endedAt);
        }

        @Override
        public Optional<Instant> latestOpenStart() {
            if (failOnLatestOpen) {
                throw new IllegalStateException("DB 장애");
            }
            return latestOpenStart;
        }

        @Override
        public Optional<Instant> lastCollectedBefore(Instant before) {
            return lastCollectedAt.filter(at -> at.isBefore(before));
        }
    }
}
