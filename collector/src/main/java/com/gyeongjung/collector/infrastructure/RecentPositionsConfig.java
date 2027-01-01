package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PositionLog;
import com.gyeongjung.collector.RecentPositions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

// 수집은 worker만 하지만 조회는 api가 하므로 역할 조건을 걸지 않는다.
@Configuration(proxyBeanMethods = false)
class RecentPositionsConfig {

    @Bean
    RecentPositions recentPositions(JdbcTemplate jdbc) {
        return new JdbcRecentPositions(jdbc);
    }

    // 통과 기록만 쓰고, 그 일은 worker만 한다.
    @Bean
    @ConditionalOnProperty(name = "app.role", havingValue = "worker")
    PositionLog positionLog(JdbcTemplate jdbc) {
        return new JdbcPositionLog(jdbc);
    }
}
