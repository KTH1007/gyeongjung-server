package com.gyeongjung.passage.infrastructure;

import com.gyeongjung.passage.TrainDelays;
import com.gyeongjung.schedule.ServiceCalendar;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

// 기록은 worker만 하지만 조회는 api가 하므로 역할 조건을 걸지 않는다.
@Configuration(proxyBeanMethods = false)
class TrainDelaysConfig {

    @Bean
    TrainDelays trainDelays(JdbcTemplate jdbc, ServiceCalendar calendar, Clock clock) {
        return new JdbcTrainDelays(jdbc, calendar, clock);
    }
}
