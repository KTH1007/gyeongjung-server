package com.gyeongjung.passage.infrastructure;

import com.gyeongjung.collector.PositionLog;
import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.passage.application.RecordPassagesUseCase;
import com.gyeongjung.passage.application.ScheduledArrivals;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.Timetable;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

// 수집하는 worker만 기록한다. api에도 만들면 복제본 수만큼 같은 일을 한다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "passage.recording.enabled", havingValue = "true")
@RequiredArgsConstructor
class PassageConfig {

    private final JdbcTemplate jdbc;
    private final TransactionOperations transactions;
    private final OpsNotifier notifier;
    private final Clock clock;

    @Bean
    PassageRecorder passageRecorder(
            PositionLog positionLog,
            StationLine line,
            ServiceCalendar calendar,
            Timetable timetable) {
        RecordPassagesUseCase recordPassages =
                new RecordPassagesUseCase(
                        positionLog,
                        line,
                        calendar,
                        new ScheduledArrivals(calendar, timetable),
                        new JdbcPassageStore(jdbc),
                        transactions,
                        clock);
        return new PassageRecorder(recordPassages::recordNew, notifier);
    }
}
