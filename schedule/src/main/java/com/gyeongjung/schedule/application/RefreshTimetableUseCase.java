package com.gyeongjung.schedule.application;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.schedule.application.port.out.TimetableSource;
import com.gyeongjung.schedule.application.port.out.TimetableStore;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

@Slf4j
@RequiredArgsConstructor
public class RefreshTimetableUseCase {

    private static final Duration PERIOD = Duration.ofDays(30);

    private final StationLine line;
    private final TimetableSource source;
    private final TimetableStore store;
    private final BatchHistory history;
    private final TransactionOperations transactions;
    private final OpsNotifier notifier;
    private final Clock clock;
    private final Duration interval;

    public void refreshIfDue() {
        List<Target> targets;
        try {
            targets = dueTargets();
        } catch (RuntimeException e) {
            log.error("시간표 기한 확인 실패", e);
            notifier.notify(
                    new OpsAlert(
                            Severity.WARN,
                            "시간표 기한 확인 실패",
                            "저장된 시간표를 그대로 쓰고 다음 확인 때 다시 시도함. " + e.getMessage()));
            return;
        }
        refreshAll(targets);
    }

    private void refreshAll(List<Target> targets) {
        List<String> failures = new ArrayList<>();
        for (Target target : targets) {
            try {
                refresh(target);
            } catch (RuntimeException e) {
                log.warn("시간표 갱신 실패: {}", target.batchName(), e);
                failures.add(target.batchName() + " " + e.getMessage());
            }
            if (!pause()) {
                return;
            }
        }
        report(targets.size(), failures);
    }

    // 역과 표마다 성공 시각을 따로 남겨서, 실패한 것만 다음 확인 때 다시 받는다.
    private List<Target> dueTargets() {
        Instant now = clock.instant();
        List<Target> due = new ArrayList<>();
        for (Target target : allTargets()) {
            if (isDue(target, now)) {
                due.add(target);
            }
        }
        return due;
    }

    private List<Target> allTargets() {
        List<Target> targets = new ArrayList<>();
        for (Station station : line.stations()) {
            // 실시간 위치에 나오지 않는 도라산은 시간표와 비교할 일이 없다.
            if (station.seoulId() != null) {
                targets.add(new Target(TimetableKind.WEEKDAY, station.code()));
                targets.add(new Target(TimetableKind.HOLIDAY, station.code()));
            }
        }
        return targets;
    }

    private boolean isDue(Target target, Instant now) {
        Optional<Instant> last = history.lastSuccess(target.batchName());
        return last.isEmpty() || !now.isBefore(last.get().plus(PERIOD));
    }

    private void refresh(Target target) {
        // API를 부르는 동안 DB 연결을 쥐지 않도록 받아 오기는 트랜잭션 밖에서 한다.
        List<TimetableRow> rows = source.fetch(target.kind(), target.stationCode());
        Instant now = clock.instant();
        transactions.executeWithoutResult(status -> {
            store.replace(target.kind(), target.stationCode(), rows, now);
            history.recordSuccess(target.batchName(), now);
        });
    }

    // KRIC에 요청이 몰리지 않게 쉰다. 서버가 꺼지는 중이면 false를 돌려준다.
    private boolean pause() {
        try {
            Thread.sleep(interval);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void report(int total, List<String> failures) {
        if (!failures.isEmpty()) {
            notifier.notify(
                    new OpsAlert(
                            Severity.WARN,
                            "시간표 " + total + "건 중 " + failures.size() + "건 갱신 실패",
                            "저장된 시간표를 그대로 쓰고 다음 확인 때 다시 받음. 첫 실패: " + failures.getFirst()));
            return;
        }
        if (total > 0) {
            log.info("시간표 {}건을 받아 저장했다", total);
        }
    }

    private record Target(TimetableKind kind, String stationCode) {

        String batchName() {
            return "timetable:" + kind + ":" + stationCode;
        }
    }
}
