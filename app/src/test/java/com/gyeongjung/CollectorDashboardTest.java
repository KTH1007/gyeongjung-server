package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 패널의 지표 이름이 틀려도 Grafana는 오류 없이 빈 그래프만 보여 줘서, 파일의 식을 직접 본다.
class CollectorDashboardTest {

    private static final Path DASHBOARDS = RepositoryRoot.path().resolve("ops/grafana/dashboards");
    private static final JsonMapper JSON = new JsonMapper();
    private static final Pattern COLLECTOR_METRIC = Pattern.compile("collector_[a-z_]+");

    // CollectorMetricsIT가 앱이 실제로 이 이름으로 내보내는지 본다.
    private static final List<String> EXPORTED =
            List.of(
                    "collector_poll_total",
                    "collector_events_new_total",
                    "collector_rows_skipped_total",
                    "collector_last_success_timestamp_seconds",
                    "collector_api_calls_today");

    // hour()는 UTC라서 KST 05:30~01:00이 20:30~16:00이다.
    private static final String SERVICE_HOURS =
            "and on() (hour() < 16 or hour() > 20 or (hour() == 20 and minute() >= 30))";

    @Test
    void 수집기_지표_5개를_모두_보여_준다() throws IOException {
        // when
        List<String> shown = collectorMetricsInQueries();

        // then
        assertThat(shown).containsAll(EXPORTED);
    }

    @Test
    void 없는_수집기_지표를_조회하지_않는다() throws IOException {
        // when
        List<String> shown = collectorMetricsInQueries();

        // then
        assertThat(shown).isNotEmpty().isSubsetOf(EXPORTED);
    }

    @Test
    void 경과_시간은_수집하지_않는_밤에_계산하지_않는다() throws IOException {
        // when
        List<String> elapsed =
                queries().stream()
                        .filter(q -> q.contains("collector_last_success_timestamp_seconds"))
                        .toList();

        // then
        assertThat(elapsed).isNotEmpty().allSatisfy(q -> assertThat(q).endsWith(SERVICE_HOURS));
    }

    @Test
    void 오늘_호출_수의_최댓값은_하루_한도_1000이다() throws IOException {
        // when
        List<JsonNode> panels =
                panels().stream()
                        .filter(panel -> panel.toString().contains("collector_api_calls_today"))
                        .toList();

        // then
        assertThat(panels)
                .singleElement()
                .satisfies(panel ->
                        assertThat(panel.at("/fieldConfig/defaults/max").asInt()).isEqualTo(1000));
    }

    @Test
    void 대시보드_uid는_서로_겹치지_않는다() throws IOException {
        // when
        List<String> uids;
        try (Stream<Path> files = Files.list(DASHBOARDS)) {
            uids = files.map(file -> JSON.readTree(file.toFile()).get("uid").asString()).toList();
        }

        // then
        assertThat(uids).isNotEmpty().doesNotHaveDuplicates();
    }

    private static List<String> collectorMetricsInQueries() throws IOException {
        return queries().stream()
                .flatMap(query -> COLLECTOR_METRIC.matcher(query).results())
                .map(MatchResult::group)
                .distinct()
                .toList();
    }

    private static List<String> queries() throws IOException {
        return panels().stream()
                .flatMap(panel -> panel.get("targets").valueStream())
                .map(target -> target.get("expr").asString())
                .toList();
    }

    private static List<JsonNode> panels() throws IOException {
        String json = Files.readString(DASHBOARDS.resolve("collector.json"));
        return JSON.readTree(json).get("panels").valueStream().toList();
    }
}
