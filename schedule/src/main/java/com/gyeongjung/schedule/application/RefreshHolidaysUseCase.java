package com.gyeongjung.schedule.application;

import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.schedule.application.port.out.HolidaySource;
import com.gyeongjung.schedule.application.port.out.HolidayStore;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionOperations;

@Slf4j
@RequiredArgsConstructor
public class RefreshHolidaysUseCase {

    private static final String BATCH = "holiday";

    // 한 달로 하면 갑자기 정해진 임시공휴일을 놓치기 쉽다.
    private static final Duration PERIOD = Duration.ofDays(7);
    private static final int MONTHS = 12;

    private final HolidaySource source;
    private final HolidayStore store;
    private final BatchHistory history;
    private final TransactionOperations transactions;
    private final OpsNotifier notifier;
    private final Clock clock;

    // 예외를 밖으로 던지면 로그에만 남아서, 여기서 운영 채널에 알리고 다음 확인 때 다시 시도한다.
    public void refreshIfDue() {
        Instant now = clock.instant();
        try {
            if (isDue(now)) {
                refresh(now);
            }
        } catch (RuntimeException e) {
            log.error("공휴일 갱신 실패", e);
            notifier.notify(
                    new OpsAlert(
                            Severity.WARN,
                            "공휴일 갱신 실패",
                            "저장된 공휴일을 그대로 쓰고 다음 확인 때 다시 시도함. " + e.getMessage()));
        }
    }

    private boolean isDue(Instant now) {
        Optional<Instant> last = history.lastSuccess(BATCH);
        return last.isEmpty() || !now.isBefore(last.get().plus(PERIOD));
    }

    private void refresh(Instant now) {
        // API를 부르는 동안 DB 연결을 쥐지 않도록 받아 오기는 트랜잭션 밖에서 한다.
        List<Holiday> holidays = fetchFrom(YearMonth.from(AppTimeZone.inKst(now)));
        if (holidays.isEmpty()) {
            throw new IllegalStateException("12개월 동안 공휴일이 하나도 없다. 응답 형식이 바뀌었을 수 있다.");
        }
        transactions.executeWithoutResult(status -> {
            store.saveAll(holidays, now);
            history.recordSuccess(BATCH, now);
        });
        log.info("공휴일 {}건을 받아 저장했다", holidays.size());
    }

    private List<Holiday> fetchFrom(YearMonth first) {
        List<Holiday> holidays = new ArrayList<>();
        for (int i = 0; i < MONTHS; i++) {
            holidays.addAll(source.fetch(first.plusMonths(i)));
        }
        return holidays;
    }
}
