package com.gyeongjung.collector.infrastructure;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WatchdogLoopTest {

    private final AtomicInteger checks = new AtomicInteger();
    private WatchdogLoop loop;

    @AfterEach
    void tearDown() {
        if (loop != null && loop.isRunning()) {
            loop.stop();
        }
    }

    @Test
    void 시작하면_정한_간격마다_확인한다() {
        // given
        loop = new WatchdogLoop(checks::incrementAndGet, Duration.ofMillis(20), true);

        // when
        loop.start();

        // then
        await().atMost(Duration.ofSeconds(2)).until(() -> checks.get() >= 3);
    }

    @Test
    void 확인이_예외를_던져도_다음_확인을_계속한다() {
        // given
        loop =
                new WatchdogLoop(
                        () -> {
                            checks.incrementAndGet();
                            throw new IllegalStateException("확인 실패");
                        },
                        Duration.ofMillis(20),
                        true);

        // when
        loop.start();

        // then
        await().atMost(Duration.ofSeconds(2)).until(() -> checks.get() >= 3);
    }

    @Test
    void 멈추면_더_확인하지_않는다() {
        // given
        loop = new WatchdogLoop(checks::incrementAndGet, Duration.ofMillis(20), true);
        loop.start();
        await().until(() -> checks.get() >= 1);

        // when
        loop.stop();
        int stoppedAt = checks.get();

        // then
        await().during(Duration.ofMillis(200)).until(() -> checks.get() == stoppedAt);
    }

    @Test
    void 멈출_때_돌던_확인이_끝나기를_기다린다() {
        // given
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean released = new AtomicBoolean();
        loop =
                new WatchdogLoop(
                        () -> {
                            started.countDown();
                            spinUntil(released);
                        },
                        Duration.ofMillis(20),
                        true);
        loop.start();
        await().until(() -> started.getCount() == 0);

        // when
        CompletableFuture<Void> stopping = CompletableFuture.runAsync(loop::stop);

        // then
        await().during(Duration.ofMillis(200)).until(() -> !stopping.isDone());
        released.set(true);
        await().atMost(Duration.ofSeconds(1)).until(stopping::isDone);
    }

    // 중단 요청을 무시하고 풀어 줄 때까지 도는 확인을 흉내 낸다.
    private static void spinUntil(AtomicBoolean released) {
        while (!released.get()) {
            Thread.onSpinWait();
        }
    }
}
