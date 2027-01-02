package com.gyeongjung.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class TimetableRefetchMigrationIT extends MySqlContainerSupport {

    private static final String BEFORE = "12";

    @Autowired JdbcConnectionDetails connection;

    // 통과 기록은 예정 시각의 첫 값을 지킨다. 홀짝이 반대인 옛 셔틀 시각이 남아 있으면 틀린 판정이 굳는다.
    @Test
    void 옛_셔틀_시각만_지우고_바뀌는_일곱_역만_다시_받게_한다() {
        // given
        DriverManagerDataSource database = emptyDatabase();
        JdbcTemplate jdbc = new JdbcTemplate(database);
        Flyway.configure().dataSource(database).target(BEFORE).load().migrate();
        insertStop(jdbc, "K335", "2601");
        insertStop(jdbc, "K335", "5158");
        insertStop(jdbc, "K123", "5126");
        for (String station :
                List.of(
                        "K322", "K323", "K324", "K325", "K326", "K327", "K334", "K335", "K336",
                        "K337")) {
            insertSuccess(jdbc, "timetable:WEEKDAY:" + station);
            insertSuccess(jdbc, "timetable:HOLIDAY:" + station);
        }
        insertSuccess(jdbc, "holiday");

        // when
        Flyway.configure().dataSource(database).load().migrate();

        // then
        assertThat(jdbc.queryForList("select train_no from timetable", String.class))
                .containsExactlyInAnyOrder("5158", "5126");
        assertThat(jdbc.queryForList("select name from schedule_batch", String.class))
                .containsExactlyInAnyOrder(
                        "holiday",
                        "timetable:WEEKDAY:K322",
                        "timetable:HOLIDAY:K322",
                        "timetable:WEEKDAY:K327",
                        "timetable:HOLIDAY:K327",
                        "timetable:WEEKDAY:K334",
                        "timetable:HOLIDAY:K334");
    }

    private DriverManagerDataSource emptyDatabase() {
        String url = connection.getJdbcUrl().replaceFirst("/test\\b.*", "/timetable_refetch");
        return new DriverManagerDataSource(
                url + "?createDatabaseIfNotExist=true", "root", connection.getPassword());
    }

    private static void insertStop(JdbcTemplate jdbc, String station, String trainNo) {
        jdbc.update(
                """
                insert into timetable (
                    kind, station_code, train_no, arrival_seconds, created_at, updated_at)
                values ('WEEKDAY', ?, ?, 29400, utc_timestamp(3), utc_timestamp(3))
                """,
                station,
                trainNo);
    }

    private static void insertSuccess(JdbcTemplate jdbc, String name) {
        jdbc.update(
                """
                insert into schedule_batch (name, last_success_at, created_at, updated_at)
                values (?, utc_timestamp(3), utc_timestamp(3), utc_timestamp(3))
                """,
                name);
    }
}
