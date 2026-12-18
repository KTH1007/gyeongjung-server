package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.CollectPositionsUseCase;
import com.gyeongjung.collector.application.DailyCallBudget;
import com.gyeongjung.collector.application.PollingRunner;
import com.gyeongjung.collector.application.port.out.PositionSource;
import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

// 서울 소스가 없으면(시험 기본값) 폴링도 만들지 않는다. 소스 값에 오타가 있으면 소스 빈이 없어 기동이 실패해 바로 드러난다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "seoul.source")
class PollingConfig {

    // 스프링 종료 단계 한도(30초)와 컨테이너 종료 대기(40초) 안에 진행 중인 수집을 마치게 한다.
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(25);

    @Bean
    CollectPositionsUseCase collectPositionsUseCase(
            PositionSource source,
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            TransactionOperations transactions) {
        return new CollectPositionsUseCase(
                source, new JdbcPositionEventStore(jdbc), events, transactions);
    }

    @Bean
    MySqlCollectorLock collectorLock(DataSource dataSource) {
        return new MySqlCollectorLock(dataSource);
    }

    @Bean
    PollingRunner pollingRunner(
            CollectPositionsUseCase collect,
            JdbcTemplate jdbc,
            MySqlCollectorLock lock,
            Clock clock) {
        return new PollingRunner(
                collect,
                new PollingSchedule(),
                new DailyCallBudget(new JdbcApiCallLedger(jdbc)),
                lock,
                clock);
    }

    @Bean
    PollingLoop pollingLoop(
            PollingRunner runner,
            MySqlCollectorLock lock,
            @Value("${collector.polling.enabled}") boolean enabled) {
        return new PollingLoop(runner::runOnce, lock::release, STOP_TIMEOUT, enabled);
    }
}
