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

// Dependabot 설정이 정한 버전 정책을 지키는지 읽어서 확인한다. 규칙이 지워져도 CI는 모르고, 다음 월요일에 같은 PR이 또 생길 뿐이다.
class DependabotConfigTest {

    @Test
    void docker_compose_항목은_nginx의_마이너와_메이저_업데이트를_무시한다() throws IOException {
        // given: nginx는 안정 계열(1.30.x)에 머문다. 메인라인(1.31.x)은 올리지 않고 패치만 받는다
        Map<String, Object> composeEntry = updateEntry("docker-compose");

        // when
        List<String> ignoredTypes = ignoredUpdateTypes(composeEntry, "nginx");

        // then
        assertThat(ignoredTypes)
                .as("nginx에 걸린 무시 규칙의 update-types")
                .containsExactlyInAnyOrder(
                        "version-update:semver-minor", "version-update:semver-major");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> updateEntry(String ecosystem) throws IOException {
        String text = Files.readString(RepositoryFiles.root().resolve(".github/dependabot.yml"));
        Map<String, Object> config = new Yaml(new SafeConstructor(new LoaderOptions())).load(text);
        List<Map<String, Object>> updates = (List<Map<String, Object>>) config.get("updates");
        return updates.stream()
                .filter(entry -> ecosystem.equals(entry.get("package-ecosystem")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(ecosystem + " 항목이 dependabot.yml에 없다"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> ignoredUpdateTypes(Map<String, Object> entry, String dependency) {
        List<Map<String, Object>> ignore =
                (List<Map<String, Object>>) entry.getOrDefault("ignore", List.of());
        return ignore.stream()
                .filter(rule -> dependency.equals(rule.get("dependency-name")))
                .flatMap(rule ->
                        ((List<String>) rule.getOrDefault("update-types", List.of())).stream())
                .toList();
    }
}
