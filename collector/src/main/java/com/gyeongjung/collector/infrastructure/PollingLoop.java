package com.gyeongjung.collector.infrastructure;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

// 다음 차례를 이번 차례가 끝난 뒤 예약해서, 스레드 하나로 호출이 겹치지 않는다.
@Slf4j
public class PollingLoop implements SmartLifecycle {

    private final Supplier<Duration> tick;
    private final Runnable cleanup;
    private final Duration stopTimeout;
    private final boolean autoStartup;
    private volatile boolean running;
    private ScheduledThreadPoolExecutor executor;

    public PollingLoop(
            Supplier<Duration> tick, Runnable cleanup, Duration stopTimeout, boolean autoStartup) {
        this.tick = tick;
        this.cleanup = cleanup;
        this.stopTimeout = stopTimeout;
        this.autoStartup = autoStartup;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        executor =
                new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().name("polling").factory());
        // 멈출 때 기다리던 다음 차례(최대 90초)까지 기다리지 않게 한다.
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        running = true;
        executor.execute(this::runTick);
    }

    private void runTick() {
        Duration delay = tick.get();
        if (!running) {
            return;
        }
        try {
            executor.schedule(this::runTick, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // 확인과 예약 사이에 멈춘 경우다. 이미 멈추는 중이라 할 일이 없다.
            log.debug("멈추는 중이라 다음 차례를 예약하지 않았다");
        }
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(stopTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("진행 중인 수집이 {} 안에 끝나지 않아 끊는다", stopTimeout);
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        cleanup.run();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return autoStartup;
    }
}
