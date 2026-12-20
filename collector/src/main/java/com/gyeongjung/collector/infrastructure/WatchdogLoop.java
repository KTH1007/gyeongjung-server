package com.gyeongjung.collector.infrastructure;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;

// 폴링과 다른 스레드에서 워치독 확인을 부른다. 폴링 스레드가 걸려도 이 스레드는 돈다.
@Slf4j
public class WatchdogLoop implements SmartLifecycle {

    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(1);

    private final Runnable check;
    private final Duration interval;
    private final boolean autoStartup;
    private volatile boolean running;
    private ScheduledExecutorService executor;

    public WatchdogLoop(Runnable check, Duration interval, boolean autoStartup) {
        this.check = check;
        this.interval = interval;
        this.autoStartup = autoStartup;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        // 데몬이라 남아 있어도 JVM 종료를 막지 않는다.
        executor =
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().name("polling-watchdog").daemon().factory());
        long millis = interval.toMillis();
        executor.scheduleWithFixedDelay(this::checkSafely, millis, millis, TimeUnit.MILLISECONDS);
        running = true;
    }

    // 주기 실행기는 작업이 한 번 예외를 던지면 다음 실행을 조용히 멈춘다.
    private void checkSafely() {
        try {
            check.run();
        } catch (RuntimeException e) {
            log.error("워치독 확인이 실패했다", e);
        }
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        executor.shutdownNow();
        awaitRunningCheck();
    }

    // 돌던 확인이 멈춘 뒤에 끝나 알림을 보내지 않게 기다린다. 디스코드가 느려도 종료가 오래 막히지 않게 상한을 둔다.
    private void awaitRunningCheck() {
        try {
            executor.awaitTermination(STOP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
