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
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

// 수집이 5분 넘게 끊긴 구간을 기록하고 알린다. 폴링 스레드에서만 부른다.
public final class GapTracker {

    private static final Duration THRESHOLD = Duration.ofMinutes(5);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String RESTART = "RESTART";
    // 실패 없이 성공 사이가 벌어졌으면 차례가 늦어진 것이다.
    private static final String STALL = "STALL";

    private final CollectionGapStore store;
    private final OpsNotifier notifier;
    private final PollingSchedule schedule;
    // 알림은 바로 보내고 기록은 여기 쌓았다가 쓴다. DB가 실패하면 다음 차례에 같은 순서로 다시 쓴다.
    private final Deque<Runnable> unsaved = new ArrayDeque<>();

    // 밤은 끊김이 아니라서 마지막 성공이 밤 앞이면 다음 05:30으로 옮겨 센다.
    private Instant countBase;
    private Instant openGapStart;
    private String lastFailure = STALL;

    public GapTracker(CollectionGapStore store, OpsNotifier notifier, PollingSchedule schedule) {
        this.store = store;
        this.notifier = notifier;
        this.schedule = schedule;
    }

    public void onSuccess(Instant now) {
        if (countBase != null) {
            passNights(now);
            endHole(now);
        }
        countBase = now;
        lastFailure = STALL;
        saveAll();
    }

    public void onFailure(Instant now, String reason) {
        if (countBase == null) {
            countBase = now;
        }
        lastFailure = reason;
        passNights(now);
        if (openGapStart == null && longerThanThreshold(countBase, now)) {
            openGap(countBase, now, reason);
        }
        saveAll();
    }

    // 잠금을 얻은 시각으로 부른다. 이 worker가 꺼져 있던(또는 앞선 worker가 죽어 있던) 동안의 끊김을 센다.
    public void reconcile(Instant lockedAt) {
        saveAll();
        Optional<Instant> leftover = store.latestOpenStart();
        if (leftover.isPresent()) {
            // 끊긴 채 꺼졌다. 그때 이미 알렸으니 같은 갭을 이어 가고 다시 알리지 않는다.
            openGapStart = leftover.get();
            countBase = leftover.get();
            return;
        }
        openGapStart = null;
        Optional<Instant> lastCollected = store.lastCollectedBefore(lockedAt);
        if (lastCollected.isEmpty()) {
            return;
        }
        countBase = lastCollected.get();
        lastFailure = RESTART;
        passNights(lockedAt);
        if (longerThanThreshold(countBase, lockedAt)) {
            openGap(countBase, lockedAt, RESTART);
        }
        saveAll();
    }

    private void passNights(Instant now) {
        Instant end = windowEnd(countBase);
        while (end.isBefore(now)) {
            endBeforeNight(end);
            countBase = schedule.nextWindowStart(AppTimeZone.inKst(end)).toInstant();
            end = windowEnd(countBase);
        }
    }

    private void endBeforeNight(Instant end) {
        if (openGapStart != null) {
            closeGap(end, "운행 종료로 끊김 마감");
            return;
        }
        if (longerThanThreshold(countBase, end)) {
            recordPast(countBase, end);
        }
    }

    private void endHole(Instant now) {
        if (openGapStart != null) {
            closeGap(now, "수집 복구");
            return;
        }
        if (longerThanThreshold(countBase, now)) {
            recordPast(countBase, now);
        }
    }

    private void openGap(Instant since, Instant until, String reason) {
        openGapStart = since;
        notifier.notify(
                new OpsAlert(
                        Severity.WARN,
                        "수집 끊김",
                        time(since) + "부터 " + minutes(since, until) + "분째 (원인 " + reason + ")"));
        unsaved.add(() -> store.open(since, reason));
    }

    private void closeGap(Instant end, String title) {
        Instant start = openGapStart;
        openGapStart = null;
        notifier.notify(
                new OpsAlert(
                        Severity.INFO,
                        title,
                        time(start) + " ~ " + time(end) + " (" + minutes(start, end) + "분)"));
        unsaved.add(() -> store.closeOpen(end));
    }

    // 실패가 5분을 넘기 전에 회복했거나 밤 앞에서 끝나서, 끊김이 지나고 나서야 알게 된 경우다.
    private void recordPast(Instant start, Instant end) {
        String reason = lastFailure;
        String detail =
                String.format(
                        "%s ~ %s (%d분, 원인 %s)",
                        time(start), time(end), minutes(start, end), reason);
        notifier.notify(new OpsAlert(Severity.INFO, "지난 수집 끊김", detail));
        unsaved.add(() -> store.open(start, reason));
        unsaved.add(() -> store.closeOpen(end));
    }

    private void saveAll() {
        while (!unsaved.isEmpty()) {
            unsaved.peekFirst().run();
            unsaved.removeFirst();
        }
    }

    private Instant windowEnd(Instant time) {
        return schedule.nextWindowEnd(AppTimeZone.inKst(time)).toInstant();
    }

    private static boolean longerThanThreshold(Instant from, Instant to) {
        return Duration.between(from, to).compareTo(THRESHOLD) > 0;
    }

    private static String time(Instant instant) {
        return AppTimeZone.inKst(instant).format(TIME);
    }

    private static long minutes(Instant from, Instant to) {
        return Duration.between(from, to).toMinutes();
    }
}
