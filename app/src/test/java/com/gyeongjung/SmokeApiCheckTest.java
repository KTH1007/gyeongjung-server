package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

// 스모크가 api를 보지 않으면 외부 요청이 모두 실패하는 배포도 성공으로 끝난다.
class SmokeApiCheckTest {

    // nginx를 거친 요청은 FAKE_BROKEN_PATH가 든 주소만 실패한다. 받은 주소는 파일에 남긴다.
    private static final String FAKE_DOCKER =
            """
            #!/bin/bash
            case "$*" in
              *" exec -T nginx wget "*)
                echo "${@: -1}" >> "$FAKE_DIR/requests.txt"
                [[ -z "$FAKE_BROKEN_PATH" || "${@: -1}" != *"$FAKE_BROKEN_PATH"* ]] ;;
              *) exit 1 ;;
            esac
            """;

    // Prometheus가 세어 준 api 수로 FAKE_API_COUNT를 답한다. 빈 값이면 결과가 없는 것이다.
    private static final String FAKE_CURL =
            """
            #!/bin/bash
            count=1
            case "$*" in *'job="api"'*) count=$FAKE_API_COUNT ;; esac
            [ -n "$count" ] && echo '{"data":{"result":[{"value":[0,"'"$count"'"]}]}}' && exit
            echo '{"data":{"result":[]}}'
            """;

    @TempDir private Path temp;

    @BeforeEach
    void 가짜_명령을_놓는다() throws IOException {
        installFake("docker", FAKE_DOCKER);
        installFake("curl", FAKE_CURL);
    }

    @Test
    void api가_모두_수집되고_공개_경로가_응답하면_통과한다() throws IOException, InterruptedException {
        // when
        String output = smoke(String.valueOf(apiReplicas()), "");

        // then
        assertThat(output)
                .contains("OK   api up")
                .contains("OK   /api/v1/stations\n")
                .contains("OK   /api/v1/stations/K312/trains?direction=YONGMUN\n");
        assertThat(Files.readAllLines(temp.resolve("requests.txt")))
                .containsExactly(
                        "http://127.0.0.1/api/v1/stations",
                        "http://127.0.0.1/api/v1/stations/K312/trains?direction=YONGMUN");
    }

    @Test
    void api가_하나라도_모자라면_실패한다() throws IOException, InterruptedException {
        // when
        String output = smoke(String.valueOf(apiReplicas() - 1), "");

        // then
        assertThat(output).contains("FAIL api 타깃이 up이 아니다 (1/2)");
    }

    @Test
    void api가_모두_없으면_0개로_세어_실패한다() throws IOException, InterruptedException {
        // when
        String output = smoke("", "");

        // then
        assertThat(output).contains("FAIL api 타깃이 up이 아니다 (0/2)");
    }

    @Test
    void 공개_경로가_하나라도_응답하지_않으면_실패한다() throws IOException, InterruptedException {
        // when
        String output = smoke(String.valueOf(apiReplicas()), "/trains");

        // then
        assertThat(output)
                .contains("OK   /api/v1/stations\n")
                .contains("FAIL /api/v1/stations/K312/trains?direction=YONGMUN");
    }

    private static int apiReplicas() throws IOException {
        Map<String, Object> compose =
                new Yaml()
                        .load(
                                Files.readString(
                                        RepositoryRoot.path().resolve("docker-compose.yml")));
        Map<?, ?> services = (Map<?, ?>) compose.get("services");
        Map<?, ?> api = (Map<?, ?>) services.get("api");
        Map<?, ?> deploy = (Map<?, ?>) api.get("deploy");
        return (Integer) deploy.get("replicas");
    }

    private String smoke(String apiCount, String brokenPath)
            throws IOException, InterruptedException {
        Path smoke = RepositoryRoot.path().toAbsolutePath().normalize().resolve("ops/smoke.sh");
        File output = temp.resolve("output.txt").toFile();
        ProcessBuilder builder = new ProcessBuilder("bash", smoke.toString());
        // 개발자의 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다.
        builder.environment()
                .keySet()
                .removeIf(name -> "PROMETHEUS_URL".equals(name) || name.startsWith("EXPECTED_"));
        builder.environment().put("PATH", temp + File.pathSeparator + System.getenv("PATH"));
        builder.environment().put("FAKE_DIR", temp.toString());
        builder.environment().put("FAKE_API_COUNT", apiCount);
        builder.environment().put("FAKE_BROKEN_PATH", brokenPath);
        Process process = builder.redirectErrorStream(true).redirectOutput(output).start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        assertThat(finished).as("smoke.sh가 60초 안에 끝나야 한다").isTrue();
        return Files.readString(output.toPath());
    }

    private void installFake(String name, String script) throws IOException {
        Path file = temp.resolve(name);
        Files.writeString(file, script);
        assertThat(file.toFile().setExecutable(true)).as("가짜 %s를 실행 가능하게 만든다", name).isTrue();
    }
}
