package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.ServiceCalendar;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class ServiceCalendarConfig {

    @Bean
    ServiceCalendar serviceCalendar(JdbcTemplate jdbc) {
        return new ServiceCalendar(new JdbcHolidays(jdbc));
    }
}
