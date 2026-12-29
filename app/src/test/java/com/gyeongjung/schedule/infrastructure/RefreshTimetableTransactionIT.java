package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.RefreshTimetableUseCase;
import com.gyeongjung.schedule.application.TimetableRow;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.shared.MySqlContainerSupport;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class RefreshTimetableTransactionIT extends MySqlContainerSupport {

    private static final Station GURI = new Station("K123", "1063075123", "구리", 41, null, true);

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from timetable");
    }

    @Test
    void 성공_기록에_실패하면_이전_시간표가_남는다() {
        // given
        JdbcTimetableStore store = new JdbcTimetableStore(jdbcTemplate);
        store.replace(TimetableKind.WEEKDAY, GURI.code(), List.of(row("5001")), Instant.now());
        RefreshTimetableUseCase useCase =
                new RefreshTimetableUseCase(
                        new StationLine(List.of(GURI)),
                        (kind, stationCode) -> List.of(row("5003")),
                        store,
                        new FailingHistory(),
                        transactions,
                        alert -> {},
                        Clock.systemUTC(),
                        Duration.ZERO);

        // when
        useCase.refreshIfDue();

        // then
        assertThat(jdbcTemplate.queryForList("select train_no from timetable", String.class))
                .containsExactly("5001");
    }

    private static TimetableRow row(String trainNo) {
        return new TimetableRow(trainNo, new ScheduledStop(19_020, 19_050));
    }

    private static final class FailingHistory implements BatchHistory {

        @Override
        public Optional<Instant> lastSuccess(String batch) {
            return Optional.empty();
        }

        @Override
        public void recordSuccess(String batch, Instant at) {
            throw new IllegalStateException("기록 실패");
        }
    }
}
