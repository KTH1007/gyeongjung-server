package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.ops.OpsAlert;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class PassageRecorderTest {

    private static final PositionCollected SIGNAL =
            new PositionCollected(Instant.parse("2026-12-30T04:12:00Z"), List.of());

    private final List<OpsAlert> alerts = new CopyOnWriteArrayList<>();
    private final AtomicInteger runs = new AtomicInteger();
    private PassageRecorder recorder;

    @AfterEach
    void stop() {
        recorder.stop();
    }

    @Test
    void 켜지면_신호가_없어도_밀린_것을_기록한다() {
        // given
        recorder = recorder(() -> {});

        // when
        recorder.start();

        // then
        awaitRuns(1);
    }

    // 신호를 준 쪽이 기다리게 되면 시험이 끝나지 않아서 시간을 제한한다.
    @Test
    @Timeout(10)
    void 기록이_오래_걸려도_신호를_준_쪽은_기다리지_않고_밀린_신호는_한_번으로_합친다() {
        // given
        CountDownLatch release = new CountDownLatch(1);
        recorder = recorder(() -> awaitQuietly(release));
        recorder.start();
        awaitRuns(1);

        // when
        for (int signal = 0; signal < 10; signal++) {
            recorder.on(SIGNAL);
        }
        release.countDown();

        // then
        awaitRuns(2);
        await().during(Duration.ofMillis(300)).until(() -> runs.get() == 2);
    }

    @Test
    void 실패가_이어지면_한_번만_알리고_다시_되면_복구를_알린다() {
        // given
        recorder =
                recorder(() -> {
                    if (runs.get() <= 3) {
                        throw new IllegalStateException("DB에 연결하지 못함");
                    }
                });
        recorder.start();
        awaitRuns(1);

        // when
        for (int run = 2; run <= 5; run++) {
            recorder.on(SIGNAL);
            awaitRuns(run);
        }

        // then
        await().until(() -> alerts.size() == 2);
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("통과 기록 실패", "통과 기록 복구");
        assertThat(alerts.getFirst().detail()).contains("DB에 연결하지 못함");
    }

    @Test
    void 멈출_때는_하던_기록에_중단을_알리고_끝나기를_기다린다() {
        // given
        AtomicInteger interrupted = new AtomicInteger();
        recorder =
                recorder(() -> {
                    try {
                        Thread.sleep(Duration.ofSeconds(30));
                    } catch (InterruptedException e) {
                        interrupted.incrementAndGet();
                        throw new IllegalStateException("꺼지는 중에 난 오류", e);
                    }
                });
        recorder.start();
        awaitRuns(1);

        // when
        recorder.stop();

        // then
        assertThat(interrupted).hasValue(1);
        assertThat(alerts).isEmpty();
        recorder.on(SIGNAL);
        assertThat(runs).hasValue(1);
    }

    @Test
    void 실패한_뒤_다시_하는_중에_꺼지면_복구를_알리지_않는다() {
        // given
        recorder =
                recorder(() -> {
                    if (runs.get() == 1) {
                        throw new IllegalStateException("DB에 연결하지 못함");
                    }
                    // RecordPassagesUseCase처럼 중단되면 예외 없이 끝난다.
                    awaitQuietly(new CountDownLatch(1));
                });
        recorder.start();
        await().until(() -> alerts.size() == 1);
        recorder.on(SIGNAL);
        awaitRuns(2);

        // when
        recorder.stop();

        // then
        assertThat(alerts).extracting(OpsAlert::title).containsExactly("통과 기록 실패");
    }

    private PassageRecorder recorder(Runnable recordNew) {
        return new PassageRecorder(
                () -> {
                    runs.incrementAndGet();
                    recordNew.run();
                },
                alerts::add);
    }

    private void awaitRuns(int expected) {
        await().until(() -> runs.get() == expected);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
