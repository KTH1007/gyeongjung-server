package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.PositionSource;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// api 역할과 로컬, 시험은 키 없이 떠야 하고 실제 서울 API를 부르면 안 되므로, 일꾼이 실시간 소스를 고를 때만 만든다.
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.role", havingValue = "worker")
@ConditionalOnProperty(name = "seoul.source", havingValue = "live")
@EnableConfigurationProperties(SeoulApiProperties.class)
class SeoulApiConfig {

    @Bean
    PositionSource seoulPositionSource(SeoulApiProperties properties, Clock clock) {
        return new SeoulPositionClient(properties, clock);
    }
}
