package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.Timetable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class TimetableConfig {

    @Bean
    Timetable timetable(JdbcTemplate jdbc) {
        return new JdbcTimetable(jdbc);
    }
}
