package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PollingLoopTest {

    private final AtomicInteger ticks = new AtomicInteger();
    private final AtomicBoolean cleanedUp = new AtomicBoolean();
    private PollingLoop loop;

    @AfterEach
    void tearDown() {
        if (loop != null && loop.isRunning()) {
            loop.stop();
        }
    }

    @Test
    void 시작하면_바로_한_차례를_돌고_정한_시간_뒤에_다시_돈다() {
        // given
        loop =
                loop(
                        () -> {
                            ticks.incrementAndGet();
                            return Duration.ofMillis(50);
                        },
                        Duration.ofSeconds(5));

        // when
        loop.start();

        // then
        await().atMost(Duration.ofSeconds(2)).until(() -> ticks.get() >= 3);
    }

    @Test
    void 멈추면_기다리던_다음_차례를_부르지_않고_바로_끝난다() {
        // given
        loop =
                loop(
                        () -> {
                            ticks.incrementAndGet();
                            return Duration.ofHours(1);
                        },
                        Duration.ofSeconds(5));
        loop.start();
        await().until(() -> ticks.get() == 1);

        // when
        long started = System.nanoTime();
        loop.stop();

        // then
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
        assertThat(ticks.get()).isEqualTo(1);
        assertThat(cleanedUp).isTrue();
        assertThat(loop.isRunning()).isFalse();
    }

    @Test
    void 멈추면_진행_중인_차례를_마친_뒤에_정리한다() throws Exception {
        // given
        CountDownLatch inTick = new CountDownLatch(1);
        CountDownLatch finishTick = new CountDownLatch(1);
        AtomicBoolean tickCompleted = new AtomicBoolean();
        loop =
                loop(
                        () -> {
                            inTick.countDown();
                            awaitQuietly(finishTick);
                            tickCompleted.set(true);
                            return Duration.ofHours(1);
                        },
                        Duration.ofSeconds(5));
        loop.start();
        inTick.await();

        // when
        CompletableFuture<Void> stopping = CompletableFuture.runAsync(loop::stop);
        Thread.sleep(200);
        boolean cleanedUpBeforeTickEnded = cleanedUp.get();
        finishTick.countDown();
        stopping.get(2, TimeUnit.SECONDS);

        // then
        assertThat(cleanedUpBeforeTickEnded).isFalse();
        assertThat(tickCompleted).isTrue();
        assertThat(cleanedUp).isTrue();
    }

    @Test
    void 진행_중인_차례가_너무_길면_끊고_정리한다() throws Exception {
        // given
        CountDownLatch inTick = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        loop =
                loop(
                        () -> {
                            inTick.countDown();
                            try {
                                Thread.sleep(Duration.ofMinutes(1));
                            } catch (InterruptedException e) {
                                interrupted.set(true);
                                Thread.currentThread().interrupt();
                            }
                            return Duration.ofHours(1);
                        },
                        Duration.ofMillis(200));
        loop.start();
        inTick.await();

        // when
        loop.stop();

        // then
        await().atMost(Duration.ofSeconds(2)).untilTrue(interrupted);
        assertThat(cleanedUp).isTrue();
    }

    private PollingLoop loop(Supplier<Duration> tick, Duration stopTimeout) {
        return new PollingLoop(tick, () -> cleanedUp.set(true), stopTimeout, true);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
