package com.gyeongjung.status;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class StationApiIT extends MySqlContainerSupport {

    // KST 2026-12-24 12:00
    private static final Instant NOW = Instant.parse("2026-12-24T03:00:00Z");
    private static final String TRAINS = "/api/v1/stations/{code}/trains";

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbcTemplate;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void 역_목록은_노선_순서의_58개이고_공개할_칸만_있다() throws Exception {
        mockMvc.perform(get("/api/v1/stations"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.data", hasSize(58)))
                .andExpect(jsonPath("$.data[0].name").value("도라산"))
                .andExpect(jsonPath("$.data[55].name").value("지평"))
                .andExpect(jsonPath("$.data[57].name").value("서울"))
                .andExpect(
                        jsonPath(
                                "$.data[0].keys()",
                                containsInAnyOrder("code", "name", "observable", "directions")));
    }

    @Test
    void 방면_이름은_갈라지는_곳에_맞춰_다르다() throws Exception {
        mockMvc.perform(get("/api/v1/stations"))
                .andExpect(labelsOf("가좌", "문산 방면", "용문·서울 방면"))
                .andExpect(labelsOf("공덕", "문산 방면", "용문 방면"))
                .andExpect(labelsOf("신촌", "문산 방면", "서울 방면"))
                .andExpect(labelsOf("도라산", "용문·서울 방면"))
                .andExpect(labelsOf("지평", "문산 방면"))
                .andExpect(labelsOf("서울", "문산 방면"));
    }

    @Test
    void 공덕으로_오는_용문_방면_열차를_준다() throws Exception {
        // given
        saveArrival("5153", "1063075314", "홍대입구", NOW.minusSeconds(19));
        saveSuccess(NOW.minusSeconds(10));

        // when & then
        mockMvc.perform(get(TRAINS, "K312").param("direction", "YONGMUN"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=15, public"))
                .andExpect(jsonPath("$.data.station.name").value("공덕"))
                .andExpect(jsonPath("$.data.collection.status").value("OK"))
                .andExpect(
                        jsonPath("$.data.collection.lastCollectedAt").value("2026-12-24T02:59:50Z"))
                .andExpect(jsonPath("$.data.trains", hasSize(1)))
                .andExpect(jsonPath("$.data.trains[0].trainNo").value("5153"))
                .andExpect(jsonPath("$.data.trains[0].destination").value("용문"))
                .andExpect(jsonPath("$.data.trains[0].currentStation.code").value("K314"))
                .andExpect(jsonPath("$.data.trains[0].trainStatus").value("ARRIVED"))
                .andExpect(jsonPath("$.data.trains[0].stopsAway").value(2))
                .andExpect(jsonPath("$.data.trains[0].lastSeenAt").value("2026-12-24T02:59:41Z"))
                .andExpect(
                        jsonPath(
                                "$.data.trains[0].keys()",
                                containsInAnyOrder(
                                        "trainNo",
                                        "destination",
                                        "express",
                                        "lastTrain",
                                        "currentStation",
                                        "trainStatus",
                                        "stopsAway",
                                        "lastSeenAt")));
    }

    @Test
    void 없는_역은_404이고_캐시하지_않는다() throws Exception {
        mockMvc.perform(get(TRAINS, "K999").param("direction", "YONGMUN"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("STATION_NOT_FOUND"));
    }

    @Test
    void 방면이_없거나_틀리면_400이고_캐시하지_않는다() throws Exception {
        mockMvc.perform(get(TRAINS, "K312"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get(TRAINS, "K312").param("direction", "BUSAN"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private static ResultMatcher labelsOf(String name, String... labels) {
        return jsonPath(
                "$.data[?(@.name == '" + name + "')].directions[*].label", contains(labels));
    }

    private void saveArrival(String trainNo, String stationId, String name, Instant receivedAt) {
        jdbcTemplate.update(
                "insert into raw_position_event (train_no, station_id, station_name, train_status,"
                        + " direction, destination_id, destination_name, express, last_car,"
                        + " received_at, polled_at)"
                        + " values (?, ?, ?, 1, 1, '1063075137', '용문', false, false, ?, ?)",
                trainNo,
                stationId,
                name,
                utc(receivedAt),
                utc(NOW));
    }

    private void saveSuccess(Instant at) {
        jdbcTemplate.update(
                "insert into api_call_ledger"
                        + " (call_date, calls, last_success_at, created_at, updated_at)"
                        + " values ('2026-12-24', 1, ?, ?, ?)",
                utc(at),
                utc(at),
                utc(at));
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    // 수집 상태가 시험을 돌리는 시각(새벽이면 CLOSED)에 따라 달라지지 않게 시계를 고정한다.
    @TestConfiguration
    static class FixedClock {

        @Bean
        @Primary
        Clock noon() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
