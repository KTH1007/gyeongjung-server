package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.LoggedPosition;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.PositionLog;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcPositionLogIT extends MySqlContainerSupport {

    // KST 2026-12-24 12:00
    private static final Instant NOON = Instant.parse("2026-12-24T03:00:00Z");

    @Autowired PositionLog positionLog;
    @Autowired JdbcTemplate jdbcTemplate;

    private JdbcPositionEventStore store;

    @BeforeEach
    void setUp() {
        store = new JdbcPositionEventStore(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
    }

    @Test
    void 서울이_준_시각과_상관없이_저장된_순서로_준다() {
        // given
        PositionEvent savedFirst = position("5101", TrainStatus.ARRIVED, NOON);
        PositionEvent savedLater = position("5102", TrainStatus.ENTERING, NOON.minusSeconds(60));
        store.saveNewOnly(List.of(savedFirst), NOON);
        store.saveNewOnly(List.of(savedLater), NOON.plusSeconds(90));

        // when
        List<LoggedPosition> positions = positionLog.after(0, 10);

        // then
        assertThat(positions)
                .extracting(LoggedPosition::event)
                .containsExactly(savedFirst, savedLater);
    }

    @Test
    void 나눠_읽어도_빠지거나_겹치지_않는다() {
        // given
        PositionEvent first = position("5101", TrainStatus.ARRIVED, NOON);
        PositionEvent second = position("5102", TrainStatus.ARRIVED, NOON);
        PositionEvent third = position("5103", TrainStatus.ARRIVED, NOON);
        store.saveNewOnly(List.of(first, second, third), NOON);

        // when
        List<LoggedPosition> page = positionLog.after(0, 2);
        List<LoggedPosition> nextPage = positionLog.after(page.getLast().id(), 2);

        // then
        assertThat(page).extracting(LoggedPosition::event).containsExactly(first, second);
        assertThat(nextPage).extracting(LoggedPosition::event).containsExactly(third);
    }

    @Test
    void 끝까지_읽었으면_비어_있다() {
        // given
        store.saveNewOnly(List.of(position("5101", TrainStatus.ARRIVED, NOON)), NOON);
        long lastId = positionLog.after(0, 10).getLast().id();

        // when
        List<LoggedPosition> positions = positionLog.after(lastId, 10);

        // then
        assertThat(positions).isEmpty();
    }

    private static PositionEvent position(String trainNo, TrainStatus status, Instant receivedAt) {
        return new PositionEvent(
                trainNo,
                "1063075123",
                "구리",
                status,
                Direction.TOWARD_YONGMUN,
                "1063075137",
                "용문",
                true,
                false,
                receivedAt);
    }
}
