package com.gyeongjung.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class TimetableIT extends MySqlContainerSupport {

    private static final String GURI = "K123";
    private static final String GONGDEOK = "K312";
    private static final int AT_0810 = 29_400;
    private static final int AT_0811 = 29_460;
    private static final int AT_0930 = 34_200;

    @Autowired Timetable timetable;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from timetable");
    }

    @Test
    void 같은_열차번호라도_고른_표의_시각을_준다() {
        // given
        insert(TimetableKind.WEEKDAY, GURI, "5153", AT_0810, AT_0811);
        insert(TimetableKind.HOLIDAY, GURI, "5153", AT_0930, AT_0930);

        // when & then
        assertThat(timetable.findStops(TimetableKind.WEEKDAY, List.of("5153")))
                .isEqualTo(
                        Map.of(new TrainStop("5153", GURI), new ScheduledStop(AT_0810, AT_0811)));
        assertThat(timetable.findStops(TimetableKind.HOLIDAY, List.of("5153")))
                .isEqualTo(
                        Map.of(new TrainStop("5153", GURI), new ScheduledStop(AT_0930, AT_0930)));
    }

    @Test
    void 고른_열차들이_서는_역을_모두_준다() {
        // given
        insert(TimetableKind.WEEKDAY, GURI, "5153", AT_0810, AT_0811);
        insert(TimetableKind.WEEKDAY, GONGDEOK, "5153", AT_0930, AT_0930);
        insert(TimetableKind.WEEKDAY, GURI, "5155", AT_0930, AT_0930);
        insert(TimetableKind.WEEKDAY, GURI, "5157", AT_0930, AT_0930);

        // when
        Map<TrainStop, ScheduledStop> stops =
                timetable.findStops(TimetableKind.WEEKDAY, List.of("5153", "5155"));

        // then
        assertThat(stops)
                .containsOnlyKeys(
                        new TrainStop("5153", GURI),
                        new TrainStop("5153", GONGDEOK),
                        new TrainStop("5155", GURI));
    }

    @Test
    void 시발역은_출발만_종착역은_도착만_있다() {
        // given
        insert(TimetableKind.WEEKDAY, GURI, "5153", null, AT_0810);
        insert(TimetableKind.WEEKDAY, GONGDEOK, "5153", AT_0930, null);

        // when
        Map<TrainStop, ScheduledStop> stops =
                timetable.findStops(TimetableKind.WEEKDAY, List.of("5153"));

        // then
        assertThat(stops)
                .containsEntry(new TrainStop("5153", GURI), new ScheduledStop(null, AT_0810))
                .containsEntry(new TrainStop("5153", GONGDEOK), new ScheduledStop(AT_0930, null));
    }

    @Test
    void 시간표에_없는_열차이거나_열차를_주지_않으면_비어_있다() {
        // given
        insert(TimetableKind.WEEKDAY, GURI, "5153", AT_0810, AT_0811);

        // when & then
        assertThat(timetable.findStops(TimetableKind.WEEKDAY, List.of("7101"))).isEmpty();
        assertThat(timetable.findStops(TimetableKind.WEEKDAY, List.of())).isEmpty();
    }

    @Test
    void 한_표에서_같은_열차와_역은_한_번만_들어간다() {
        // given
        insert(TimetableKind.WEEKDAY, GURI, "5153", AT_0810, AT_0811);

        // when & then
        assertThatThrownBy(() -> insert(TimetableKind.WEEKDAY, GURI, "5153", AT_0930, AT_0930))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private void insert(
            TimetableKind kind,
            String stationCode,
            String trainNo,
            Integer arrivalSeconds,
            Integer departureSeconds) {
        jdbcTemplate.update(
                "insert into timetable (kind, station_code, train_no, arrival_seconds,"
                        + " departure_seconds, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, utc_timestamp(3), utc_timestamp(3))",
                kind.name(),
                stationCode,
                trainNo,
                arrivalSeconds,
                departureSeconds);
    }
}
