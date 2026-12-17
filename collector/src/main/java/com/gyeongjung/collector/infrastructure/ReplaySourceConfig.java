package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.PositionSource;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

// 로컬은 키 없이 수집 흐름을 돌려야 하므로, 일꾼이 재생 소스를 고르면 앱 자원의 녹화본을 쓴다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "seoul.source", havingValue = "replay")
class ReplaySourceConfig {

    @Bean
    PositionSource replayPositionSource(Clock clock) {
        return new ReplayPositionSource(
                new ClassPathResource("replay/seoul-position-2026-11-10.jsonl"), clock);
    }
}
