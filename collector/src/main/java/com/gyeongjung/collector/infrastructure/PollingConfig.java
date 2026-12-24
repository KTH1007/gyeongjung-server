package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PollingSchedule;
import com.gyeongjung.collector.application.CollectPositionsUseCase;
import com.gyeongjung.collector.application.DailyCallBudget;
import com.gyeongjung.collector.application.GapTracker;
import com.gyeongjung.collector.application.PollingRunner;
import com.gyeongjung.collector.application.PollingWatchdog;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.ops.OpsNotifier;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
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
    // 5분 알림 판단에 30초 간격이면 충분하다.
    private static final Duration WATCHDOG_INTERVAL = Duration.ofSeconds(30);

    @Bean
    CollectorMetrics collectorMetrics(MeterRegistry registry, JdbcTemplate jdbc, Clock clock) {
        return new CollectorMetrics(registry, new JdbcApiCallLedger(jdbc), clock);
    }

    @Bean
    CollectPositionsUseCase collectPositionsUseCase(
            PositionSource source,
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            TransactionOperations transactions,
            CollectorMetrics metrics) {
        return new CollectPositionsUseCase(
                source,
                new JdbcPositionEventStore(jdbc),
                new JdbcApiCallLedger(jdbc),
                events,
                transactions,
                metrics);
    }

    @Bean
    MySqlCollectorLock collectorLock(DataSource dataSource) {
        return new MySqlCollectorLock(dataSource);
    }

    @Bean
    GapTracker gapTracker(
            EntityManager entityManager, TransactionOperations transactions, OpsNotifier notifier) {
        return new GapTracker(
                new JpaCollectionGapStore(entityManager, transactions),
                notifier,
                new PollingSchedule());
    }

    @Bean
    PollingRunner pollingRunner(
            CollectPositionsUseCase collect,
            JdbcTemplate jdbc,
            MySqlCollectorLock lock,
            GapTracker gaps,
            Clock clock) {
        return new PollingRunner(
                collect, new DailyCallBudget(new JdbcApiCallLedger(jdbc)), lock, gaps, clock);
    }

    @Bean
    PollingWatchdog pollingWatchdog(OpsNotifier notifier) {
        return new PollingWatchdog(notifier, new ExitProcessTerminator());
    }

    @Bean
    PollingLoop pollingLoop(
            PollingRunner runner,
            MySqlCollectorLock lock,
            PollingWatchdog watchdog,
            Clock clock,
            @Value("${collector.polling.enabled}") boolean enabled) {
        return new PollingLoop(
                () -> tickThenBeat(runner, watchdog, clock), lock::release, STOP_TIMEOUT, enabled);
    }

    @Bean
    WatchdogLoop watchdogLoop(
            PollingWatchdog watchdog,
            Clock clock,
            @Value("${collector.polling.enabled}") boolean enabled) {
        return new WatchdogLoop(() -> watchdog.check(clock.instant()), WATCHDOG_INTERVAL, enabled);
    }

    // 차례가 끝까지 돌았을 때만 박동을 남긴다. 걸리거나 Error로 죽으면 박동이 끊겨 워치독이 잡는다.
    private static Duration tickThenBeat(
            PollingRunner runner, PollingWatchdog watchdog, Clock clock) {
        Duration delay = runner.runOnce();
        watchdog.beat(clock.instant());
        return delay;
    }
}
