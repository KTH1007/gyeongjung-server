package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.CollectPositionsUseCase;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "management.server.port=0",
            "seoul.source=replay"
        })
class CollectorMetricsIT extends MySqlContainerSupport {

    // KST 2026-11-10 10:00. 재생 소스는 이 시계로 응답 시각을 찍는다.
    private static final Instant DAYTIME = Instant.parse("2026-11-10T01:00:00Z");

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalManagementPort int managementPort;
    @Autowired CollectPositionsUseCase collect;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from raw_position_event");
    }

    @Test
    void 한_번_수집하면_management_포트에_수집기_지표가_모두_나온다() throws Exception {
        // given
        collect.collectOnce();

        // when
        String body = scrape();

        // then
        assertThat(body)
                .contains("collector_poll_total")
                .contains("collector_events_new_total")
                .contains("collector_rows_skipped_total")
                .contains("collector_last_success_timestamp_seconds")
                .contains("collector_api_calls_today");
        assertThat(body)
                .containsPattern("collector_poll_total\\{[^}]*result=\"success\"[^}]*} 1\\.0");
    }

    private String scrape() throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + managementPort
                                                + "/actuator/prometheus"))
                        .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(DAYTIME, ZoneOffset.UTC);
        }
    }
}
