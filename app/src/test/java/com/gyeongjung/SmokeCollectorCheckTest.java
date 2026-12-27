package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.PollingSchedule;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

// 스모크가 실패하면 배포가 되돌아간다. 서울 장애나 수집하지 않는 밤 때문에 되돌아가지 않는지, 수집하지 않는 배포는 되돌리는지 본다.
class SmokeCollectorCheckTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final ZonedDateTime NOON = ZonedDateTime.of(2026, 12, 22, 12, 0, 0, 0, KST);

    private static final String BUDGET_LOG = "WARN 하루 호출 예산(950회)을 다 써서 KST 자정까지 부르지 않는다\n";

    // 수집 말고 다른 검사는 모두 통과하게 답해서, 종료 코드가 수집 검사만으로 정해진다.
    private static final String FAKE_DOCKER =
            """
            #!/bin/bash
            case "$*" in
              *"GET /actuator/health "*) echo '{"status":"UP"}' ;;
              *"GET /actuator/prometheus "*) cat "$FAKE_DIR/metrics.txt" ;;
              *" logs "*) cat "$FAKE_DIR/worker.log" ;;
              *" exec -T nginx wget "*) ;;
              *) exit 1 ;;
            esac
            """;

    private static final String FAKE_CURL =
            """
            #!/bin/bash
            up=1
            case "$*" in *'job="api"'*) up=2 ;; esac
            echo '{"data":{"result":[{"value":[0,"'"$up"'"]}]}}'
            """;

    // -u가 빠지면 실행하는 컴퓨터의 시간대에 따라 결과가 달라져서 실패로 답한다.
    private static final String FAKE_DATE =
            """
            #!/bin/bash
            [ "$1" = "-u" ] || exit 1
            exec python3 -c 'import sys, time
            now = int(sys.argv[1])
            print(time.strftime(sys.argv[2][1:].replace("%s", str(now)), time.gmtime(now)))' "$FAKE_NOW" "$2"
            """;

    @TempDir private Path temp;

    @BeforeEach
    void 가짜_명령을_놓는다() throws IOException {
        installFake("docker", FAKE_DOCKER);
        installFake("curl", FAKE_CURL);
        installFake("date", FAKE_DATE);
        Files.writeString(temp.resolve("worker.log"), "");
    }

    @Test
    void 방금_수집에_성공했으면_통과한다() throws IOException, InterruptedException {
        // given
        metrics(1, 0, lastSuccessAt(NOON.minusSeconds(30)));

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("OK   수집");
        assertThat(result.exitCode()).isZero();
    }

    @Test
    void 마지막_성공이_120초를_넘으면_경고만_한다() throws IOException, InterruptedException {
        // given
        metrics(5, 3, lastSuccessAt(NOON.minusSeconds(121)));

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("WARN 수집");
        assertThat(result.exitCode()).isZero();
    }

    @Test
    void 불렀지만_한_번도_성공하지_못했으면_경고만_한다() throws IOException, InterruptedException {
        // given
        metrics(0, 1, "NaN");

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("WARN 수집");
        assertThat(result.exitCode()).isZero();
    }

    @Test
    void 예산을_다_써서_부르지_않았으면_경고만_한다() throws IOException, InterruptedException {
        // given
        metrics(0, 0, "NaN");
        Files.writeString(temp.resolve("worker.log"), BUDGET_LOG);

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("WARN 수집");
        assertThat(result.exitCode()).isZero();
    }

    @Test
    void 한_번도_부르지_않았으면_실패한다() throws IOException, InterruptedException {
        // given
        metrics(0, 0, "NaN");

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("FAIL 수집");
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @Test
    void 지표를_읽지_못하면_실패한다() throws IOException, InterruptedException {
        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("FAIL 수집 지표를 읽지 못했다");
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @Test
    void HTTP_오류를_받으면_예산_로그가_있어도_실패한다() throws IOException, InterruptedException {
        // given
        Files.writeString(temp.resolve("metrics.txt"), "HTTP/1.1 500\n\n{\"status\":500}\n");
        Files.writeString(temp.resolve("worker.log"), BUDGET_LOG);

        // when
        Result result = smokeAt(NOON);

        // then
        assertThat(result.output()).contains("FAIL 수집 지표를 읽지 못했다");
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00:59", "01:00", "04:59", "05:00"})
    void 수집하지_않는_시간에는_건너뛴다(String kstTime) throws IOException, InterruptedException {
        // given
        ZonedDateTime now =
                ZonedDateTime.of(LocalDate.of(2026, 12, 22), LocalTime.parse(kstTime), KST);
        metrics(1, 0, lastSuccessAt(now.minusSeconds(30)));
        String expected = new PollingSchedule().intervalAt(now).isPresent() ? "OK   수집" : "SKIP 수집";

        // when
        Result result = smokeAt(now);

        // then
        assertThat(result.output()).contains(expected);
        assertThat(result.exitCode()).isZero();
    }

    private void metrics(int success, int failure, String lastSuccess) throws IOException {
        String labels = "application=\"gyeongjung-server\",role=\"worker\"";
        Files.writeString(
                temp.resolve("metrics.txt"),
                """
                HTTP/1.1 200

                # TYPE collector_last_success_timestamp_seconds gauge
                collector_last_success_timestamp_seconds{%1$s} %4$s
                # TYPE collector_poll_total counter
                collector_poll_total{%1$s,result="failure"} %3$d.0
                collector_poll_total{%1$s,result="no_data"} 0.0
                collector_poll_total{%1$s,result="success"} %2$d.0
                """
                        .formatted(labels, success, failure, lastSuccess));
    }

    // 앱은 큰 수를 1.797908400123E9처럼 지수로 내보낸다.
    private static String lastSuccessAt(ZonedDateTime time) {
        return Double.toString(time.toInstant().toEpochMilli() / 1000.0);
    }

    private Result smokeAt(ZonedDateTime time) throws IOException, InterruptedException {
        Instant now = time.toInstant();
        Path smoke = RepositoryRoot.path().toAbsolutePath().normalize().resolve("ops/smoke.sh");
        File output = temp.resolve("output.txt").toFile();
        ProcessBuilder builder = new ProcessBuilder("bash", smoke.toString());
        // 개발자의 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다.
        builder.environment()
                .keySet()
                .removeIf(name -> "PROMETHEUS_URL".equals(name) || name.startsWith("EXPECTED_"));
        builder.environment().put("PATH", temp + File.pathSeparator + System.getenv("PATH"));
        builder.environment().put("FAKE_DIR", temp.toString());
        builder.environment().put("FAKE_NOW", Long.toString(now.getEpochSecond()));
        Process process = builder.redirectErrorStream(true).redirectOutput(output).start();
        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        assertThat(finished).as("smoke.sh가 60초 안에 끝나야 한다").isTrue();
        return new Result(process.exitValue(), Files.readString(output.toPath()));
    }

    private void installFake(String name, String script) throws IOException {
        Path file = temp.resolve(name);
        Files.writeString(file, script);
        assertThat(file.toFile().setExecutable(true)).as("가짜 %s를 실행 가능하게 만든다", name).isTrue();
    }

    private record Result(int exitCode, String output) {}
}
