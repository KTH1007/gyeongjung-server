package com.gyeongjung.station.infrastructure;

import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class StationConfig {

    private static final String SELECT_ALL =
            "select code, seoul_id, name, main_order, seoul_order, observable"
                    + " from station order by id";

    // 역은 마이그레이션으로만 바뀌고 그때는 앱도 새로 뜨므로, 기동할 때 한 번만 읽는다.
    @Bean
    StationLine stationLine(JdbcTemplate jdbc) {
        return new StationLine(jdbc.query(SELECT_ALL, (row, rowNumber) -> toStation(row)));
    }

    private static Station toStation(ResultSet row) throws SQLException {
        return new Station(
                row.getString("code"),
                row.getString("seoul_id"),
                row.getString("name"),
                row.getObject("main_order", Integer.class),
                row.getObject("seoul_order", Integer.class),
                row.getBoolean("observable"));
    }
}
