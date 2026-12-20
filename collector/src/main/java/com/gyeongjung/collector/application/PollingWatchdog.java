package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.ProcessTerminator;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;

// 차례가 끝나지 않는 멈춤(교착, 무한 대기, Error로 죽은 루프)을 잡는다.
// 결과가 와야 움직이는 GapTracker는 이 경우를 보지 못한다.
public final class PollingWatchdog {

    private static final Duration ALERT_AFTER = Duration.ofMinutes(5);
    private static final Duration TERMINATE_AFTER = Duration.ofMinutes(10);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final OpsNotifier notifier;
    private final ProcessTerminator terminator;
    private final PollingSchedule schedule = new PollingSchedule();

    // 폴링 스레드가 쓰고 감시 스레드가 읽는다.
    private volatile Instant lastBeat;
    // 아래는 감시 스레드만 쓴다.
    private Instant firstCheckAt;
    private Instant alertedBeat;
    private boolean terminating;

    public PollingWatchdog(OpsNotifier notifier, ProcessTerminator terminator) {
        this.notifier = notifier;
        this.terminator = terminator;
    }

    public void beat(Instant now) {
        lastBeat = now;
    }

    public void check(Instant now) {
        if (terminating) {
            return;
        }
        // 밤에는 루프가 05:30까지 자서 박동이 없는 게 정상이다.
        if (schedule.intervalAt(AppTimeZone.inKst(now)).isEmpty()) {
            return;
        }
        Instant beat = lastBeatOr(now);
        if (alertedBeat != null && beat.isAfter(alertedBeat)) {
            notifyResumed(beat);
        }
        Instant since = countFrom(beat, now);
        Duration stalled = Duration.between(since, now);
        if (stalled.compareTo(TERMINATE_AFTER) > 0) {
            terminate(since, stalled);
            return;
        }
        if (stalled.compareTo(ALERT_AFTER) > 0 && alertedBeat == null) {
            notifyStalled(beat, since, stalled);
        }
    }

    private void notifyResumed(Instant beat) {
        alertedBeat = null;
        notifier.notify(new OpsAlert(Severity.INFO, "폴링 재개", time(beat) + "에 차례가 다시 끝남"));
    }

    private void notifyStalled(Instant beat, Instant since, Duration stalled) {
        alertedBeat = beat;
        notifier.notify(
                new OpsAlert(
                        Severity.WARN,
                        "폴링 멈춤",
                        time(since) + "부터 " + stalled.toMinutes() + "분째 차례가 끝나지 않음"));
    }

    private void terminate(Instant since, Duration stalled) {
        terminating = true;
        notifier.notify(
                new OpsAlert(
                        Severity.CRITICAL,
                        "폴링 멈춤, 재시작",
                        time(since) + "부터 " + stalled.toMinutes() + "분째 차례가 끝나지 않아 worker를 종료함"));
        terminator.terminate();
    }

    // 첫 차례부터 걸리면 박동이 없어 멈춤을 영영 못 알아채서, 처음 확인한 때를 기준으로 삼는다.
    private Instant lastBeatOr(Instant now) {
        Instant beat = lastBeat;
        if (beat != null) {
            return beat;
        }
        if (firstCheckAt == null) {
            firstCheckAt = now;
        }
        return firstCheckAt;
    }

    // 밤에는 차례가 없어 박동이 멎는 게 정상이라, 밤 앞 박동이면 05:30부터 센다.
    private Instant countFrom(Instant beat, Instant now) {
        Instant restart = schedule.nextWindowStart(AppTimeZone.inKst(beat)).toInstant();
        return restart.isAfter(now) ? beat : restart;
    }

    private static String time(Instant instant) {
        return TIME.format(AppTimeZone.inKst(instant));
    }
}
