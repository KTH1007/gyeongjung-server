package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 갱신 컨테이너의 시작 명령(ops/tls/renew-loop.sh)의 약속을 지킨다. certbot은 가짜로 바꿔 끼우고, 알림은 진짜 python3로
// 이 컴퓨터의 웹훅 수신기에 보내서 전송 코드까지 확인한다. 실제 Discord와 실제 certbot 갱신은 서버에서 확인한다.
class TlsRenewLoopTest {

    // 호출 인자는 FAKE_STATE/calls.log에 남긴다. FAKE_CERTBOT_EXITS는 호출 순서대로 쓸 종료 코드 목록이다(없으면 0).
    private static final String FAKE_CERTBOT =
            """
            #!/bin/bash
            echo "certbot $*" >> "$FAKE_STATE/calls.log"
            n=$(( $(cat "$FAKE_STATE/count" 2>/dev/null || echo 0) + 1 ))
            echo "$n" > "$FAKE_STATE/count"
            echo "SECRET-CERTBOT-OUTPUT" >&2
            code=$(echo "${FAKE_CERTBOT_EXITS:-0}" | cut -d' ' -f"$n")
            exit "${code:-0}"
            """;

    @TempDir Path temp;

    private HttpServer receiver;
    private final List<Post> posts = new CopyOnWriteArrayList<>();

    private record Post(String body, String contentType, String userAgent) {}

    private record Result(int exitCode, String output, List<String> calls) {}

    @AfterEach
    void stopReceiver() {
        if (receiver != null) {
            receiver.stop(0);
        }
    }

    @Test
    void 시작하자마자_한_번_갱신하고_정해진_횟수만큼_반복한다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "3"));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).hasSize(3);
    }

    @Test
    void certbot에는_renew와_비대화_옵션을_넘긴다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "1"));

        // then: 무작위 대기는 cron용이라 상시 루프에서는 꺼서 멈춤 신호가 8분씩 밀리지 않게 한다
        assertThat(result.calls()).hasSize(1);
        assertThat(result.calls().get(0))
                .startsWith("certbot renew")
                .contains("--non-interactive")
                .contains("--no-random-sleep-on-renew");
    }

    @Test
    void 성공하면_알림을_보내지_않는다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "2"));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).hasSize(2);
        assertThat(posts).isEmpty();
    }

    @Test
    void 실패하면_디스코드로_환경_이름과_종료_코드를_알린다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "1", "FAKE_CERTBOT_EXITS", "7"));

        // then
        assertThat(result.exitCode()).as("루프 자체는 실패해도 계속 돌아야 하므로 0으로 끝난다").isZero();
        assertThat(posts).hasSize(1);
        Post post = posts.get(0);
        assertThat(post.body()).contains("[prod]").contains("인증서 갱신에 실패했다").contains("종료 코드 7");
        assertThat(post.contentType()).contains("application/json");
        // Discord 앞단은 파이썬 기본 User-Agent를 막는 경우가 있어 직접 정한다
        assertThat(post.userAgent()).isNotBlank().doesNotContain("Python-urllib");
    }

    @Test
    void 실패_알림에는_웹훅_주소와_certbot_출력을_넣지_않는다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "1", "FAKE_CERTBOT_EXITS", "1"));

        // then
        assertThat(posts).hasSize(1);
        assertThat(posts.get(0).body())
                .doesNotContain("/hook")
                .doesNotContain("SECRET-CERTBOT-OUTPUT");
        assertThat(result.output()).as("웹훅 주소는 로그에도 남기지 않는다").doesNotContain("/hook");
    }

    @Test
    void 연속으로_실패하면_시도마다_알린다() throws Exception {
        // when
        run(Map.of("RENEW_MAX_RUNS", "2", "FAKE_CERTBOT_EXITS", "1"));

        // then
        assertThat(posts).hasSize(2);
    }

    @Test
    void 실패_뒤_성공하면_그_뒤에는_알리지_않는다() throws Exception {
        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "3", "FAKE_CERTBOT_EXITS", "1 0"));

        // then
        assertThat(result.calls()).hasSize(3);
        assertThat(posts).hasSize(1);
    }

    @Test
    void 웹훅_주소가_없으면_알림_없이_계속_돈다() throws Exception {
        // when
        Result result =
                run(
                        Map.of(
                                "RENEW_MAX_RUNS",
                                "2",
                                "FAKE_CERTBOT_EXITS",
                                "1",
                                "DISCORD_WEBHOOK_URL",
                                ""));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).hasSize(2);
        assertThat(result.output()).contains("웹훅이 없어");
        assertThat(posts).isEmpty();
    }

    @Test
    void 웹훅_전송이_실패해도_계속_돈다() throws Exception {
        // given: 아무도 듣지 않는 포트
        String closed = "http://127.0.0.1:" + FreePort.pick() + "/hook";

        // when
        Result result =
                run(
                        Map.of(
                                "RENEW_MAX_RUNS",
                                "2",
                                "FAKE_CERTBOT_EXITS",
                                "1",
                                "DISCORD_WEBHOOK_URL",
                                closed));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).hasSize(2);
        assertThat(result.output()).contains("알림 전송에 실패");
    }

    @Test
    void 종료_신호를_받으면_대기_중에도_바로_끝난다() throws Exception {
        // given: 다음 갱신까지 300초를 기다리는 중
        // 출력은 파일로 받는다. Process.destroy()가 출력 파이프를 닫으면 종료 로그를 쓰던 셸이 SIGPIPE로 죽는다(시험 쪽 사정이다).
        ProcessBuilder builder = builder(Map.of("RENEW_INTERVAL_SECONDS", "300"));
        builder.redirectOutput(temp.resolve("output.log").toFile());
        Process process = builder.start();
        try {
            Path calls = temp.resolve("state/calls.log");
            waitUntil(() -> Files.exists(calls) && readLines(calls).size() >= 1);

            // when
            long start = System.nanoTime();
            process.destroy();
            boolean finished = process.waitFor(10, TimeUnit.SECONDS);

            // then
            assertThat(finished).as("종료 신호 뒤 10초 안에 끝나야 한다").isTrue();
            assertThat(process.exitValue()).isZero();
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).isLessThan(5);
        } finally {
            // 시험이 실패해도 300초를 기다리는 셸이 남지 않게 한다
            process.destroyForcibly();
        }
    }

    @Test
    void 기본_갱신_주기는_하루_두_번이다() throws IOException {
        // given: certbot은 하루에 두 번 돌리라고 권한다. 갱신은 만료 30일 전부터 되므로 주기가 짧아도 인증서를 낭비하지 않는다
        String script = Files.readString(RepositoryFiles.root().resolve("ops/tls/renew-loop.sh"));

        // when
        Matcher matcher = Pattern.compile("RENEW_INTERVAL_SECONDS:-(\\d+)").matcher(script);

        // then
        assertThat(matcher.find()).isTrue();
        assertThat(Long.parseLong(matcher.group(1))).isEqualTo(12 * 60 * 60);
    }

    // ---- 갱신은 됐는데 볼륨에 반영되지 않은 경우(배포 훅 실패) ----

    @Test
    void 갱신이_성공했어도_볼륨에_반영되지_않았으면_복사한다() throws Exception {
        // given: 훅이 실패해서 볼륨에는 옛 인증서가 남았다
        Path certs = certs("OLD-CHAIN", "OLD-KEY");
        lineage("api.example.com", "NEW-CHAIN", "NEW-KEY");

        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "1"));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(read(certs, "fullchain.pem")).isEqualTo("NEW-CHAIN");
        assertThat(read(certs, "privkey.pem")).isEqualTo("NEW-KEY");
        assertThat(posts).isEmpty();
    }

    @Test
    void 볼륨의_인증서가_이미_최신이면_훅을_부르지_않는다() throws Exception {
        // given
        certs("NEW-CHAIN", "NEW-KEY");
        lineage("api.example.com", "NEW-CHAIN", "NEW-KEY");
        Path hook = countingHook(0);

        // when
        run(Map.of("RENEW_MAX_RUNS", "2", "DEPLOY_HOOK", hook.toString()));

        // then
        assertThat(Files.exists(temp.resolve("hook.log"))).as("훅 호출 기록").isFalse();
    }

    @Test
    void 볼륨에_넣지_못하면_디스코드로_알리고_다음_주기에_다시_시도한다() throws Exception {
        // given
        certs("OLD-CHAIN", "OLD-KEY");
        lineage("api.example.com", "NEW-CHAIN", "NEW-KEY");
        Path hook = countingHook(1);

        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "2", "DEPLOY_HOOK", hook.toString()));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(readLines(temp.resolve("hook.log"))).hasSize(2);
        assertThat(posts).hasSize(2);
        assertThat(posts.get(0).body()).contains("[prod]").contains("볼륨").contains("넣지 못했다");
        assertThat(posts.get(0).body()).doesNotContain("/hook");
    }

    @Test
    void 스테이징_인증서는_볼륨에_넣지_않는다() throws Exception {
        // given
        Path certs = certs("OLD-CHAIN", "OLD-KEY");
        lineage("api.example.com-staging", "NEW-CHAIN", "NEW-KEY");
        Path hook = countingHook(0);

        // when
        run(Map.of("RENEW_MAX_RUNS", "1", "DEPLOY_HOOK", hook.toString()));

        // then
        assertThat(Files.exists(temp.resolve("hook.log"))).isFalse();
        assertThat(read(certs, "fullchain.pem")).isEqualTo("OLD-CHAIN");
    }

    @Test
    void 인증서가_아직_없으면_복사도_알림도_하지_않는다() throws Exception {
        // given: 첫 발급 전에는 갱신 컨테이너만 떠 있다
        Path hook = countingHook(0);

        // when
        Result result = run(Map.of("RENEW_MAX_RUNS", "2", "DEPLOY_HOOK", hook.toString()));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(Files.exists(temp.resolve("hook.log"))).isFalse();
        assertThat(posts).isEmpty();
    }

    @Test
    void certbot이_실패한_주기에도_볼륨에_반영되지_않은_인증서는_복사한다() throws Exception {
        // given
        Path certs = certs("OLD-CHAIN", "OLD-KEY");
        lineage("api.example.com", "NEW-CHAIN", "NEW-KEY");

        // when
        run(Map.of("RENEW_MAX_RUNS", "1", "FAKE_CERTBOT_EXITS", "1"));

        // then: 갱신 실패 알림은 가고, 이미 받아 둔 인증서는 볼륨에 들어간다
        assertThat(posts).hasSize(1);
        assertThat(posts.get(0).body()).contains("갱신에 실패했다");
        assertThat(read(certs, "fullchain.pem")).isEqualTo("NEW-CHAIN");
    }

    // ---- 도우미 ----

    private Path certs(String chain, String key) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("certs"));
        Files.writeString(dir.resolve("fullchain.pem"), chain);
        Files.writeString(dir.resolve("privkey.pem"), key);
        return dir;
    }

    // certbot이 만드는 모양: archive에 실제 파일, live에 그것을 가리키는 링크
    private void lineage(String name, String chain, String key) throws IOException {
        Path archive = Files.createDirectories(temp.resolve("letsencrypt/archive").resolve(name));
        Path live = Files.createDirectories(temp.resolve("letsencrypt/live").resolve(name));
        Files.writeString(archive.resolve("fullchain1.pem"), chain);
        Files.writeString(archive.resolve("privkey1.pem"), key);
        Files.createSymbolicLink(
                live.resolve("fullchain.pem"),
                Path.of("../../archive").resolve(name).resolve("fullchain1.pem"));
        Files.createSymbolicLink(
                live.resolve("privkey.pem"),
                Path.of("../../archive").resolve(name).resolve("privkey1.pem"));
    }

    // 호출 기록만 남기고 정해진 종료 코드로 끝나는 가짜 훅
    private Path countingHook(int exitCode) throws IOException {
        Path hook = temp.resolve("hook.sh");
        Files.writeString(
                hook,
                "#!/bin/sh\necho \"$RENEWED_LINEAGE\" >> \""
                        + temp.resolve("hook.log")
                        + "\"\nexit "
                        + exitCode
                        + "\n");
        return hook;
    }

    private static String read(Path dir, String name) throws IOException {
        return Files.readString(dir.resolve(name));
    }

    private Result run(Map<String, String> overrides) throws IOException, InterruptedException {
        Map<String, String> withDefaults =
                new java.util.HashMap<>(Map.of("RENEW_INTERVAL_SECONDS", "0"));
        withDefaults.putAll(overrides);
        // 출력을 파이프로 읽으면 루프가 끝나지 않는 회귀에서 시험도 끝나지 않는다. 파일로 받고 제한 시간 뒤에는 자손까지 정리한다.
        ProcessOutput run = ProcessOutput.run(builder(withDefaults), 60);
        assertThat(run.finished()).as("renew-loop.sh가 60초 안에 끝나야 한다").isTrue();
        return new Result(run.exitCode(), run.output(), readLines(temp.resolve("state/calls.log")));
    }

    private ProcessBuilder builder(Map<String, String> overrides) throws IOException {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        Path state = Files.createDirectories(temp.resolve("state"));
        Path fake = Files.writeString(bin.resolve("certbot"), FAKE_CERTBOT);
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwxr-xr-x"));
        if (receiver == null) {
            startReceiver();
        }

        ProcessBuilder builder =
                new ProcessBuilder(
                                "sh",
                                RepositoryFiles.root().resolve("ops/tls/renew-loop.sh").toString())
                        .redirectErrorStream(true);
        configure(builder.environment(), bin, state);
        builder.environment().putAll(overrides);
        return builder;
    }

    private void configure(Map<String, String> env, Path bin, Path state) {
        // 개발자의 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다.
        env.keySet()
                .removeIf(name ->
                        name.startsWith("RENEW_")
                                || name.startsWith("FAKE_")
                                || "DISCORD_WEBHOOK_URL".equals(name)
                                || "ENVIRONMENT_NAME".equals(name)
                                || "LETSENCRYPT_DIR".equals(name)
                                || "CERTS_DIR".equals(name)
                                || "DEPLOY_HOOK".equals(name));
        env.put("PATH", bin + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", state.toString());
        env.put("ENVIRONMENT_NAME", "prod");
        env.put("LETSENCRYPT_DIR", temp.resolve("letsencrypt").toString());
        env.put("CERTS_DIR", temp.resolve("certs").toString());
        env.put("DEPLOY_HOOK", RepositoryFiles.root().resolve("ops/tls/deploy-hook.sh").toString());
        env.put(
                "DISCORD_WEBHOOK_URL",
                "http://127.0.0.1:" + receiver.getAddress().getPort() + "/hook");
    }

    private void startReceiver() throws IOException {
        receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        receiver.createContext(
                "/",
                exchange -> {
                    String body =
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    StandardCharsets.UTF_8);
                    posts.add(
                            new Post(
                                    body,
                                    String.valueOf(
                                            exchange.getRequestHeaders().getFirst("Content-Type")),
                                    String.valueOf(
                                            exchange.getRequestHeaders().getFirst("User-Agent"))));
                    exchange.sendResponseHeaders(204, -1);
                    exchange.close();
                });
        receiver.start();
    }

    private static List<String> readLines(Path file) {
        try {
            return Files.exists(file) ? Files.readAllLines(file) : new ArrayList<>();
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("조건이 10초 안에 만족돼야 한다").isLessThan(deadline);
            Thread.sleep(50);
        }
    }
}
