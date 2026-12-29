package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.application.RefreshTimetableUseCase;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;

@RequiredArgsConstructor
class TimetableBatch {

    private final RefreshTimetableUseCase refreshTimetable;

    // 정한 시각에만 돌면 그때 서버가 꺼져 있을 때 건너뛴다. 켤 때와 그 뒤 하루마다 기한을 확인한다.
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.DAYS)
    void run() {
        refreshTimetable.refreshIfDue();
    }
}
