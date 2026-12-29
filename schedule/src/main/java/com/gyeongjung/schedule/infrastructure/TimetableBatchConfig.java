package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.schedule.application.RefreshTimetableUseCase;
import com.gyeongjung.schedule.application.port.out.TimetableSource;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionOperations;

// api에도 만들면 복제본 수만큼 같은 시간표를 받는다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "timetable.batch.enabled", havingValue = "true")
@EnableConfigurationProperties(KricApiProperties.class)
@EnableScheduling
@RequiredArgsConstructor
class TimetableBatchConfig {

    private final JdbcTemplate jdbc;
    private final TransactionOperations transactions;
    private final OpsNotifier notifier;
    private final Clock clock;

    @Bean
    TimetableSource timetableSource(KricApiProperties properties) {
        return new KricTimetableClient(properties);
    }

    @Bean
    TimetableBatch timetableBatch(
            StationLine line,
            TimetableSource source,
            @Value("${timetable.batch.interval}") Duration interval) {
        return new TimetableBatch(
                new RefreshTimetableUseCase(
                        line,
                        source,
                        new JdbcTimetableStore(jdbc),
                        new JdbcBatchHistory(jdbc),
                        transactions,
                        notifier,
                        clock,
                        interval));
    }
}
