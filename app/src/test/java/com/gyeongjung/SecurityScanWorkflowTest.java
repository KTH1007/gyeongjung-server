package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 주간 보안 스캔(.github/workflows/security-scan.yml)의 서드파티 이미지 목록이 compose와 어긋나지 않는지 본다.
// 이 워크플로는 월요일 스케줄과 자기 파일을 고치는 PR에서만 돌아서, compose가 바뀌어도 평소 CI가 이 목록의 깨짐을 못 잡는다.
// 백업 서비스가 생긴 뒤 우리가 빌드하는 이미지가 목록에 끼어 첫 스케줄 실행이 실패했다(2026-11-30).
class SecurityScanWorkflowTest {

    // 셸의 값이 시험 결과를 바꾸지 않게 compose가 읽는 값을 모두 직접 정한다. .env도 읽지 않게 한다.
    private static final Map<String, String> COMPOSE_ENV =
            Map.of(
                    "DB_USERNAME", "ci",
                    "DB_PASSWORD", "ci",
                    "GRAFANA_ADMIN_PASSWORD", "ci",
                    "COMPOSE_FILE", "docker-compose.yml",
                    "COMPOSE_DISABLE_ENV_FILE", "true");

    @Test
    void 서드파티_이미지_목록은_build가_없는_서비스의_이미지와_정확히_같다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given: compose가 직접 빌드하는 서비스의 이미지는 러너에 없고, 앱 이미지는 다른 작업이 스캔한다
        Map<String, Map<String, Object>> services = effectiveComposeServices(temp);
        List<String> expected = imagesOf(services, false);
        List<String> built = imagesOf(services, true);

        // when
        List<String> listed = listFromWorkflow(temp);

        // then
        assertThat(expected).as("서드파티 서비스가 있어야 이 시험이 의미가 있다").isNotEmpty();
        assertThat(built).as("빌드하는 서비스가 있어야 이 시험이 의미가 있다").isNotEmpty();
        assertThat(listed)
                .as("서드파티 이미지 목록")
                .doesNotHaveDuplicates()
                .doesNotContainAnyElementsOf(built)
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    private static List<String> imagesOf(
            Map<String, Map<String, Object>> services, boolean withBuild) {
        return services.values().stream()
                .filter(service -> service.containsKey("build") == withBuild)
                .map(service -> String.valueOf(service.get("image")))
                .distinct()
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> effectiveComposeServices(Path temp)
            throws IOException, InterruptedException {
        Path errors = temp.resolve("compose-errors.txt");
        ProcessBuilder builder =
                new ProcessBuilder("docker", "compose", "--profile", "*", "config")
                        .directory(RepositoryFiles.root().toFile())
                        .redirectError(errors.toFile());
        applyComposeEnv(builder, Map.of());
        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("docker compose config가 60초 안에 끝나야 한다").isTrue();
        assertThat(run.exitCode()).as(Files.readString(errors)).isZero();
        Map<String, Object> config =
                new Yaml(new SafeConstructor(new LoaderOptions())).load(run.output());
        return (Map<String, Map<String, Object>>) config.get("services");
    }

    // 워크플로의 목록 단계가 쓰는 명령을 그대로 꺼내 실행하고, 단계가 GITHUB_OUTPUT에 쓴 list 값을 읽는다.
    private static List<String> listFromWorkflow(Path temp)
            throws IOException, InterruptedException {
        Map<String, Object> step = listStep();
        Path output = temp.resolve("github-output.txt");
        Files.createFile(output);
        // GitHub의 기본 셸(bash -e)과 같게 돌린다
        ProcessBuilder builder =
                new ProcessBuilder("bash", "-e", "-c", String.valueOf(step.get("run")))
                        .directory(RepositoryFiles.root().toFile())
                        .redirectErrorStream(true);
        Map<String, String> stepEnv = stringMap(step.get("env"));
        applyComposeEnv(builder, stepEnv);
        builder.environment().put("GITHUB_OUTPUT", output.toString());
        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("목록 단계가 60초 안에 끝나야 한다").isTrue();
        assertThat(run.exitCode())
                .as("목록 단계 출력(jq와 docker compose가 필요하다): %s", run.output())
                .isZero();
        return parseList(Files.readAllLines(output));
    }

    private static void applyComposeEnv(ProcessBuilder builder, Map<String, String> extra) {
        builder.environment()
                .keySet()
                .removeIf(name -> name.startsWith("COMPOSE_") || COMPOSE_ENV.containsKey(name));
        builder.environment().putAll(COMPOSE_ENV);
        builder.environment().putAll(extra);
    }

    // JSON 배열은 YAML의 부분집합이라 같은 파서로 읽는다.
    @SuppressWarnings("unchecked")
    private static List<String> parseList(List<String> outputLines) {
        String line =
                outputLines.stream()
                        .filter(candidate -> candidate.startsWith("list="))
                        .reduce((first, second) -> second)
                        .orElseThrow(
                                () -> new AssertionError("단계가 list= 출력을 쓰지 않았다: " + outputLines));
        Object parsed =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(line.substring("list=".length()));
        assertThat(parsed).as("list 값은 JSON 배열이어야 한다").isInstanceOf(List.class);
        return ((List<Object>) parsed).stream().map(String::valueOf).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> listStep() throws IOException {
        Path file = RepositoryFiles.root().resolve(".github/workflows/security-scan.yml");
        Map<String, Object> workflow =
                new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(file));
        Map<String, Object> jobs = (Map<String, Object>) workflow.get("jobs");
        Map<String, Object> job = (Map<String, Object>) jobs.get("third-party-images");
        Stream<Map<String, Object>> steps = ((List<Map<String, Object>>) job.get("steps")).stream();
        return steps.filter(step -> "list".equals(step.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("third-party-images 작업에 id가 list인 단계가 없다"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> stringMap(Object value) {
        return value == null ? Map.of() : (Map<String, String>) value;
    }
}
