package com.gyeongjung.collector.application;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.port.out.CollectionGapStore;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

// 수집이 5분 넘게 끊긴 구간을 기록하고 끊김과 복구를 한 번씩 알린다. 폴링 스레드에서만 부른다.
public final class GapTracker {

    private static final Duration THRESHOLD = Duration.ofMinutes(5);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final CollectionGapStore store;
    private final OpsNotifier notifier;
    private final PollingSchedule schedule;

    // 마지막 성공 시각. 아직 성공이 없으면 첫 실패 시각.
    private Instant lastSuccessAt;
    // 열린 갭의 시작. 열린 갭이 없으면 null.
    private Instant openGapStart;

    public GapTracker(CollectionGapStore store, OpsNotifier notifier, PollingSchedule schedule) {
        this.store = store;
        this.notifier = notifier;
        this.schedule = schedule;
    }

    public void onSuccess(Instant now) {
        lastSuccessAt = now;
        if (openGapStart == null) {
            return;
        }
        Instant start = openGapStart;
        Instant end = closingTime(start, now);
        openGapStart = null;
        notifier.notify(
                new OpsAlert(
                        Severity.INFO,
                        "수집 복구",
                        time(start) + " ~ " + time(end) + " (" + minutes(start, end) + "분)"));
        store.closeOpen(end);
    }

    public void onFailure(Instant now, String reason) {
        if (openGapStart != null) {
            return;
        }
        if (lastSuccessAt == null) {
            lastSuccessAt = now;
        }
        Instant since = countFrom(now);
        if (Duration.between(since, now).compareTo(THRESHOLD) <= 0) {
            return;
        }
        openGap(since, now, reason);
    }

    // 잠금을 얻은 직후 부른다. 이 worker가 꺼져 있던(또는 앞선 worker가 죽어 있던) 동안의 끊김을 센다.
    public void reconcile(Instant now) {
        Optional<Instant> leftover = store.latestOpenStart();
        if (leftover.isPresent()) {
            // 끊긴 채 꺼졌다. 그때 이미 알렸으니 같은 갭을 이어 가고 다시 알리지 않는다.
            openGapStart = leftover.get();
            lastSuccessAt = leftover.get();
            return;
        }
        Optional<Instant> lastCollected = store.lastCollectedAt();
        if (lastCollected.isEmpty()) {
            return;
        }
        lastSuccessAt = lastCollected.get();
        Instant since = countFrom(now);
        // 밤에 떴으면 운행이 끝난 01:00까지만 끊김이다.
        Instant until = closingTime(since, now);
        if (Duration.between(since, until).compareTo(THRESHOLD) <= 0) {
            return;
        }
        openGap(since, until, "RESTART");
    }

    // 알림을 기록보다 먼저 보낸다. DB 장애로 기록이 실패해도 사람은 알아야 한다.
    private void openGap(Instant since, Instant until, String reason) {
        openGapStart = since;
        notifier.notify(
                new OpsAlert(
                        Severity.WARN,
                        "수집 끊김",
                        time(since) + "부터 " + minutes(since, until) + "분째 (원인 " + reason + ")"));
        store.open(since, reason);
    }

    // 마지막 성공 뒤에 운행이 끝난 밤이 있었으면 다시 시작한 05:30부터 센다.
    private Instant countFrom(Instant now) {
        Instant restart = schedule.nextWindowStart(AppTimeZone.inKst(lastSuccessAt)).toInstant();
        return restart.isAfter(now) ? lastSuccessAt : restart;
    }

    // 밤을 넘겨 회복했으면 그 운행이 끝난 01:00에 닫는다.
    private Instant closingTime(Instant start, Instant now) {
        Instant end = schedule.nextWindowEnd(AppTimeZone.inKst(start)).toInstant();
        return end.isBefore(now) ? end : now;
    }

    private static String time(Instant instant) {
        return AppTimeZone.inKst(instant).format(TIME);
    }

    private static long minutes(Instant from, Instant to) {
        return Duration.between(from, to).toMinutes();
    }
}
