package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.TrainStop;
import com.gyeongjung.schedule.application.TimetableRow;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcTimetableStoreIT extends MySqlContainerSupport {

    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final String GURI = "K123";
    private static final String GONGDEOK = "K312";
    private static final TimetableRow FIRST = row("5001", 19_020, 19_050);
    private static final TimetableRow SECOND = row("5003", 20_640, 20_670);
    private static final TimetableRow ADDED = row("5005", 21_570, 21_600);

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;

    private JdbcTimetableStore store;

    @BeforeEach
    void setUp() {
        store = new JdbcTimetableStore(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from timetable");
    }

    @Test
    void 없어진_열차는_지우고_새_열차를_넣는다() {
        // given
        store.replace(TimetableKind.WEEKDAY, GURI, List.of(FIRST, SECOND), NOW);

        // when
        store.replace(TimetableKind.WEEKDAY, GURI, List.of(SECOND, ADDED), NOW);

        // then
        assertThat(trainNos(TimetableKind.WEEKDAY, GURI)).containsExactly("5003", "5005");
    }

    @Test
    void 다른_역과_다른_표는_건드리지_않는다() {
        // given
        store.replace(TimetableKind.HOLIDAY, GURI, List.of(FIRST), NOW);
        store.replace(TimetableKind.WEEKDAY, GONGDEOK, List.of(SECOND), NOW);

        // when
        store.replace(TimetableKind.WEEKDAY, GURI, List.of(ADDED), NOW);

        // then
        assertThat(trainNos(TimetableKind.HOLIDAY, GURI)).containsExactly("5001");
        assertThat(trainNos(TimetableKind.WEEKDAY, GONGDEOK)).containsExactly("5003");
    }

    @Test
    void 도착과_출발을_그대로_저장하고_없는_시각은_비워_둔다() {
        // given
        TimetableRow departsOnly = row("2201", null, 18_420);
        TimetableRow arrivesOnly = row("2202", 24_390, null);

        // when
        store.replace(TimetableKind.WEEKDAY, GURI, List.of(FIRST, departsOnly, arrivesOnly), NOW);

        // then
        JdbcTimetable timetable = new JdbcTimetable(jdbcTemplate);
        assertThat(timetable.findStops(TimetableKind.WEEKDAY, List.of("5001", "2201", "2202")))
                .containsEntry(new TrainStop("5001", GURI), FIRST.stop())
                .containsEntry(new TrainStop("2201", GURI), departsOnly.stop())
                .containsEntry(new TrainStop("2202", GURI), arrivesOnly.stop());
    }

    @Test
    void 저장하다_실패하면_이전_시간표가_남는다() {
        // given
        store.replace(TimetableKind.WEEKDAY, GURI, List.of(FIRST, SECOND), NOW);
        List<Map<String, Object>> before = rows();
        List<TimetableRow> sameTrainTwice = List.of(ADDED, ADDED);

        // when
        assertThatThrownBy(() ->
                        transactions.executeWithoutResult(status ->
                                store.replace(TimetableKind.WEEKDAY, GURI, sameTrainTwice, NOW)))
                .isInstanceOf(DuplicateKeyException.class);

        // then
        assertThat(rows()).isEqualTo(before);
    }

    private List<String> trainNos(TimetableKind kind, String stationCode) {
        return jdbcTemplate.queryForList(
                "select train_no from timetable where kind = ? and station_code = ?"
                        + " order by train_no",
                String.class,
                kind.name(),
                stationCode);
    }

    private List<Map<String, Object>> rows() {
        return jdbcTemplate.queryForList("select * from timetable order by id");
    }

    private static TimetableRow row(
            String trainNo, Integer arrivalSeconds, Integer departureSeconds) {
        return new TimetableRow(trainNo, new ScheduledStop(arrivalSeconds, departureSeconds));
    }
}
