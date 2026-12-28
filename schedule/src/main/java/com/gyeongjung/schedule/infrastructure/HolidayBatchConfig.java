package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.schedule.application.RefreshHolidaysUseCase;
import com.gyeongjung.schedule.application.port.out.HolidaySource;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionOperations;

// api에도 만들면 복제본 수만큼 같은 공휴일을 받는다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "holiday.batch.enabled", havingValue = "true")
@EnableConfigurationProperties(HolidayApiProperties.class)
@EnableScheduling
class HolidayBatchConfig {

    @Bean
    HolidaySource holidaySource(HolidayApiProperties properties) {
        return new HolidayApiClient(properties);
    }

    @Bean
    HolidayBatch holidayBatch(
            HolidaySource source,
            JdbcTemplate jdbc,
            TransactionOperations transactions,
            OpsNotifier notifier,
            Clock clock) {
        return new HolidayBatch(
                new RefreshHolidaysUseCase(
                        source,
                        new JdbcHolidayStore(jdbc),
                        new JdbcBatchHistory(jdbc),
                        transactions,
                        notifier,
                        clock));
    }
}
