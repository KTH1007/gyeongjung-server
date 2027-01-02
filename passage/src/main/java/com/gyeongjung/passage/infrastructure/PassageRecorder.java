package com.gyeongjung.passage.infrastructure;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.ops.OpsNotifier;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.event.TransactionalEventListener;

// 수집이 밀리지 않게 통과 기록을 다른 스레드에서 한다.
@Slf4j
@RequiredArgsConstructor
class PassageRecorder implements SmartLifecycle {

    // 한 쪽(1,000건)을 마칠 시간이다. 차례로 멈추는 수집(25초)과 감시(1초)에 더해도 도커가 기다리는 40초 안이다.
    private static final int STOP_TIMEOUT_SECONDS = 5;

    private final Runnable recordNew;
    private final OpsNotifier notifier;
    private volatile boolean running;
    private ThreadPoolExecutor executor;
    // 기록 스레드에서만 읽고 쓴다.
    private boolean failing;

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        // 기다리는 한 번이 그때까지 밀린 것을 모두 처리하므로, 그사이에 더 온 신호는 버려도 된다.
        executor =
                new ThreadPoolExecutor(
                        1,
                        1,
                        0,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(1),
                        Thread.ofPlatform().name("passage").factory(),
                        new ThreadPoolExecutor.DiscardPolicy());
        running = true;
        executor.execute(this::recordSafely);
    }

    // 신호만 넘기고 바로 끝나서 발행 기록이 FAILED로 쌓이지 않는다. 실패하거나 놓친 것은 다음 신호 때 이어서 한다.
    @TransactionalEventListener
    public void on(PositionCollected signal) {
        if (running) {
            executor.execute(this::recordSafely);
        }
    }

    private void recordSafely() {
        try {
            recordNew.run();
            reportRecovery();
        } catch (RuntimeException e) {
            reportFailure(e);
        }
    }

    // 수집할 때마다 다시 하므로, 실패가 이어지는 동안 90초마다 알리지 않게 처음 한 번만 알린다.
    private void reportFailure(RuntimeException e) {
        if (!running) {
            log.info("꺼지는 중이라 통과 기록을 끝내지 못했다. 다음에 켜질 때 이어서 한다", e);
            return;
        }
        log.error("통과 기록 실패", e);
        if (!failing) {
            failing = true;
            notifier.notify(
                    new OpsAlert(
                            Severity.WARN,
                            "통과 기록 실패",
                            "위치 수집은 계속되고, 다음 수집 때 밀린 것까지 다시 기록함. " + e.getMessage()));
        }
    }

    private void reportRecovery() {
        // 꺼지는 중이면 밀린 것을 남긴 채 끝났을 수 있다.
        if (failing && running) {
            failing = false;
            notifier.notify(new OpsAlert(Severity.INFO, "통과 기록 복구", "밀린 통과까지 모두 기록함"));
        }
    }

    @Override
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(STOP_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                log.warn("통과 기록이 {}초 안에 멈추지 않았다. 다음에 켜질 때 이어서 한다", STOP_TIMEOUT_SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
