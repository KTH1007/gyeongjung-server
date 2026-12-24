package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.RecentPositions;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcRecentPositionsIT extends MySqlContainerSupport {

    // KST 2026-12-24 12:00
    private static final Instant NOON = Instant.parse("2026-12-24T03:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 24);

    @Autowired RecentPositions recent;
    @Autowired JdbcTemplate jdbcTemplate;

    private JdbcPositionEventStore store;
    private JdbcApiCallLedger ledger;

    @BeforeEach
    void setUp() {
        store = new JdbcPositionEventStore(jdbcTemplate);
        ledger = new JdbcApiCallLedger(jdbcTemplate);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void 열차마다_가장_최근_위치_하나만_준다() {
        // given
        PositionEvent older = arrived("5101", "1075075313", NOON.minusSeconds(120));
        PositionEvent newer = arrived("5101", "1075075312", NOON.minusSeconds(30));
        PositionEvent other = arrived("5102", "1075075314", NOON.minusSeconds(200));
        store.saveNewOnly(List.of(newer, older, other), NOON);

        // when
        List<PositionEvent> latest = recent.latestPerTrain(NOON.minusSeconds(600));

        // then
        assertThat(latest).containsExactlyInAnyOrder(newer, other);
    }

    @Test
    void 진입과_도착의_시각이_같으면_도착을_준다() {
        // given
        PositionEvent arrived = arrived("5101", "1075075312", NOON);
        PositionEvent entering = event("5101", "1075075312", TrainStatus.ENTERING, NOON);
        store.saveNewOnly(List.of(arrived, entering), NOON);

        // when
        List<PositionEvent> latest = recent.latestPerTrain(NOON.minusSeconds(600));

        // then
        assertThat(latest).containsExactly(arrived);
    }

    @Test
    void 기준_시각_전에_받아_온_위치는_빠진다() {
        // given
        Instant since = NOON.minusSeconds(600);
        PositionEvent before = arrived("5101", "1075075312", since.minusSeconds(60));
        PositionEvent onTime = arrived("5102", "1075075312", since.minusSeconds(60));
        store.saveNewOnly(List.of(before), since.minusMillis(1));
        store.saveNewOnly(List.of(onTime), since);

        // when
        List<PositionEvent> latest = recent.latestPerTrain(since);

        // then
        assertThat(latest).containsExactly(onTime);
    }

    @Test
    void 최근_위치_조회는_polled_at_인덱스를_쓴다() {
        // given
        List<PositionEvent> recording =
                new ReplayPositionSource(
                                new ClassPathResource("replay/seoul-position-2026-11-10.jsonl"),
                                Clock.fixed(NOON, ZoneOffset.UTC))
                        .fetch()
                        .events();
        for (int day = 1; day <= 20; day++) {
            Instant polledAt = NOON.minusSeconds(day * 86_400L);
            store.saveNewOnly(
                    recording.stream()
                            .map(event -> arrived(event.trainNo(), event.stationId(), polledAt))
                            .toList(),
                    polledAt);
        }
        jdbcTemplate.execute("analyze table raw_position_event");

        // when
        List<String> keys =
                jdbcTemplate.query(
                        "explain format=traditional " + JdbcRecentPositions.LATEST_PER_TRAIN,
                        (row, rowNum) -> row.getString("key"),
                        LocalDateTime.ofInstant(NOON.minusSeconds(1200), ZoneOffset.UTC));

        // then
        assertThat(keys).contains("idx_raw_position_event_polled_at");
    }

    @Test
    void 마지막_수집_시각은_가장_늦은_성공_시각이다() {
        // given
        ledger.recordSuccess(DAY.minusDays(1), NOON.minusSeconds(86_400));
        ledger.recordSuccess(DAY, NOON.minusSeconds(90));
        ledger.recordSuccess(DAY, NOON);

        // when & then
        assertThat(recent.lastCollectedAt()).contains(NOON);
    }

    @Test
    void 늦게_끝난_옛_수집이_성공_시각을_되돌리지_않는다() {
        // given
        ledger.recordSuccess(DAY, NOON);

        // when
        ledger.recordSuccess(DAY, NOON.minusSeconds(600));

        // then
        assertThat(recent.lastCollectedAt()).contains(NOON);
    }

    @Test
    void 성공한_적이_없으면_마지막_수집_시각이_비어_있다() {
        // given
        ledger.tryIncrement(DAY, 950, NOON);

        // when & then
        assertThat(recent.lastCollectedAt()).isEmpty();
    }

    @Test
    void 성공을_적어도_호출_수는_그대로다() {
        // given
        ledger.tryIncrement(DAY, 950, NOON);
        ledger.tryIncrement(DAY, 950, NOON);

        // when
        ledger.recordSuccess(DAY, NOON);

        // then
        assertThat(ledger.callsOn(DAY)).isEqualTo(2);
    }

    private static PositionEvent arrived(String trainNo, String stationId, Instant receivedAt) {
        return event(trainNo, stationId, TrainStatus.ARRIVED, receivedAt);
    }

    private static PositionEvent event(
            String trainNo, String stationId, TrainStatus status, Instant receivedAt) {
        return new PositionEvent(
                trainNo,
                stationId,
                "공덕",
                status,
                Direction.TOWARD_YONGMUN,
                "1075075338",
                "용문",
                true,
                false,
                receivedAt);
    }
}
