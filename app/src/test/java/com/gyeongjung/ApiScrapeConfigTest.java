package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// Prometheus가 api 복제본을 하나도 빠뜨리지 않고 수집하는 설정을 지킨다.
class ApiScrapeConfigTest {

    @Test
    void Prometheus는_api_복제본을_주소마다_따로_수집한다() throws IOException {
        // given
        Map<String, Object> job = scrapeJob("api");

        // when & then
        assertThat(job)
                .containsEntry("metrics_path", "/actuator/prometheus")
                .containsEntry(
                        "dns_sd_configs",
                        List.of(Map.of("names", List.of("api"), "type", "A", "port", 8081)))
                .doesNotContainKey("static_configs");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> scrapeJob(String name) throws IOException {
        Map<String, Object> config =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root()
                                                .resolve("ops/prometheus/prometheus.yml")));
        for (Map<String, Object> job : (List<Map<String, Object>>) config.get("scrape_configs")) {
            if (name.equals(job.get("job_name"))) {
                return job;
            }
        }
        throw new AssertionError("수집 작업이 없다: " + name);
    }
}
