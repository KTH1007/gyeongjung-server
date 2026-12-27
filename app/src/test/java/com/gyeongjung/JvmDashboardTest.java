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

// worker뿐 아니라 api도 복제본마다 볼 수 있는 대시보드를 지킨다. 알림의 프로세스 주소를 목록에서 골라 본다.
class JvmDashboardTest {

    @Test
    void 프로세스_목록에_worker와_api가_모두_나온다() throws IOException {
        // when
        Map<String, Object> variable = list(map(dashboard().get("templating")).get("list")).get(0);

        // then
        assertThat(variable)
                .containsEntry("name", "instance")
                .containsEntry(
                        "query",
                        "label_values(process_start_time_seconds{job=~\"worker|api\"}, instance)");
    }

    @Test
    void 앱_지표_패널은_모두_고른_프로세스의_값만_그린다() throws IOException {
        // given
        List<String> appQueries =
                queries().stream()
                        .filter(query -> query.matches(".*(jvm|process|hikaricp)_.*"))
                        .toList();

        // when & then
        assertThat(appQueries)
                .isNotEmpty()
                .allSatisfy(query ->
                        assertThat(query)
                                .contains("instance=\"$instance\"")
                                .doesNotContain("job="));
    }

    private static List<String> queries() throws IOException {
        return list(dashboard().get("panels")).stream()
                .flatMap(panel -> list(panel.get("targets")).stream())
                .map(target -> (String) target.get("expr"))
                .toList();
    }

    // JSON은 YAML로도 읽힌다.
    private static Map<String, Object> dashboard() throws IOException {
        return new Yaml(new SafeConstructor(new LoaderOptions()))
                .load(
                        Files.readString(
                                RepositoryFiles.root().resolve("ops/grafana/dashboards/jvm.json")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }
}
