package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Let's Encrypt 인증서 발급 스크립트(ops/tls/issue-cert.sh)와 certbot이 발급 뒤 돌리는 훅(ops/tls/deploy-hook.sh)의
// 약속을 지킨다.
// docker는 가짜로 바꿔 끼우고 넘긴 인자만 본다. 실제 발급은 서버에서 스테이징으로 먼저 확인한다.
class TlsIssueScriptTest {

    private static final String DOMAIN = "api.example.com";
    private static final String EMAIL = "ops@example.com";
    private static final String TOKEN = "SECRET-TOKEN-VALUE-12345";
    private static final String CHAIN =
            "-----BEGIN CERTIFICATE-----\nCHAIN-CONTENT\n-----END CERTIFICATE-----\n";
    private static final String KEY =
            "-----BEGIN "
                    + "PRIVATE KEY-----\nKEY-CONTENT-DO-NOT-PRINT\n-----END "
                    + "PRIVATE KEY-----\n";

    // 호출 인자는 FAKE_STATE/calls.log에, 넘어온 환경변수는 env.log에 남긴다. FAKE_CERTBOT_FAIL이 있으면 발급 호출이 실패한다.
    private static final String FAKE_DOCKER =
            """
            #!/bin/bash
            echo "docker $*" >> "$FAKE_STATE/calls.log"
            echo "CLOUDFLARE_CREDENTIALS_FILE=${CLOUDFLARE_CREDENTIALS_FILE:-}" >> "$FAKE_STATE/env.log"
            case " $* " in
              *" certonly "*)
                if [ -n "${FAKE_CERTBOT_FAIL:-}" ]; then echo "Challenge failed for domain" >&2; exit 1; fi
                ;;
              *" certificates "*)
                echo "Certificate Name: fake"
                ;;
              *check-cert.sh*)
                if [ -n "${FAKE_CHECK_FAIL:-}" ]; then echo "FAIL fake check" >&2; exit 1; fi
                echo "OK   fake check"
                ;;
            esac
            exit 0
            """;

    @TempDir Path temp;

    // ---- issue-cert.sh ----

    @Test
    void 모드가_없거나_잘못되면_사용법을_보이고_certbot을_부르지_않는다() throws Exception {
        // given
        List<String[]> invalid =
                List.of(new String[] {}, new String[] {"prod"}, new String[] {"Staging"});

        // when
        List<String> wrong = new ArrayList<>();
        for (String[] args : invalid) {
            Result result = issue(Map.of(), args);
            if (result.exitCode() != 2
                    || !result.output().contains("사용법")
                    || !result.calls().isEmpty()) {
                wrong.add(String.join(" ", args) + " -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("종료 코드 2와 사용법이 나오지 않은 입력").isEmpty();
    }

    @Test
    void 도메인이_올바른_이름이_아니면_거절한다() throws Exception {
        // given: 와일드카드는 DNS 검증이 필요한 별도 발급이라 쓰지 않고, 주소(IP)는 인증서를 받을 수 없다
        List<String> invalid =
                List.of(
                        "",
                        "*.example.com",
                        "https://api.example.com",
                        "api.example.com ",
                        "Api.Example.com",
                        "1.2.3.4",
                        "localhost",
                        "api_example.com",
                        "api..example.com",
                        "-api.example.com");

        // when
        List<String> wrong = new ArrayList<>();
        for (String domain : invalid) {
            Result result = issue(Map.of("TLS_DOMAIN", domain), "staging");
            if (result.exitCode() != 2 || !result.calls().isEmpty()) {
                wrong.add("'" + domain + "' -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("거절되지 않은 도메인").isEmpty();
    }

    @Test
    void 이메일이_올바르지_않으면_거절한다() throws Exception {
        // given
        List<String> invalid =
                List.of("", "ops", "ops@", "@example.com", "ops@example", "o ps@example.com");

        // when
        List<String> wrong = new ArrayList<>();
        for (String email : invalid) {
            Result result = issue(Map.of("TLS_EMAIL", email), "staging");
            if (result.exitCode() != 2 || !result.calls().isEmpty()) {
                wrong.add("'" + email + "' -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("거절되지 않은 이메일").isEmpty();
    }

    @Test
    void 토큰_파일은_절대_경로의_존재하는_파일이어야_한다() throws Exception {
        // given
        List<String> invalid =
                List.of(
                        "",
                        "relative/cloudflare.ini",
                        temp.resolve("none/cloudflare.ini").toString());

        // when
        List<String> wrong = new ArrayList<>();
        for (String path : invalid) {
            Result result = issue(Map.of("CLOUDFLARE_CREDENTIALS_FILE", path), "staging");
            if (result.exitCode() != 2 || !result.calls().isEmpty()) {
                wrong.add("'" + path + "' -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("거절되지 않은 토큰 파일 경로").isEmpty();
    }

    @Test
    void 토큰_파일이_소유자_말고_다른_사람에게_읽히면_거절한다() throws Exception {
        // given
        List<String> loose = List.of("rw-r-----", "rw-rw-rw-", "rw----r--");

        // when
        List<String> wrong = new ArrayList<>();
        for (String permissions : loose) {
            Path file =
                    credentials(
                            temp.resolve(permissions),
                            "dns_cloudflare_api_token = " + TOKEN + "\n",
                            permissions);
            Result result =
                    issue(Map.of("CLOUDFLARE_CREDENTIALS_FILE", file.toString()), "staging");
            if (result.exitCode() != 2
                    || !result.calls().isEmpty()
                    || result.output().contains(TOKEN)) {
                wrong.add(permissions + " -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("거절되지 않은 권한").isEmpty();
    }

    @Test
    void 토큰_줄이_없는_파일은_거절한다() throws Exception {
        // given
        List<String> contents =
                List.of("# 비어 있다\n", "dns_cloudflare_api_token =\n", "dns_cloudflare_api_token\n");

        // when
        List<String> wrong = new ArrayList<>();
        int index = 0;
        for (String content : contents) {
            Path file = credentials(temp.resolve("c" + index++), content, "rw-------");
            Result result =
                    issue(Map.of("CLOUDFLARE_CREDENTIALS_FILE", file.toString()), "staging");
            if (result.exitCode() != 2 || !result.calls().isEmpty()) {
                wrong.add(content.strip() + " -> " + result.exitCode());
            }
        }

        // then
        assertThat(wrong).as("거절되지 않은 토큰 파일 내용").isEmpty();
    }

    @Test
    void 전역_API_키_형식은_거절한다() throws Exception {
        // given: 전역 키는 계정 전체 권한이라 유출되면 피해가 크다. 이 존의 DNS 편집 권한만 가진 토큰만 받는다
        Path file =
                credentials(
                        temp.resolve("global"),
                        "dns_cloudflare_email = ops@example.com\ndns_cloudflare_api_key = GLOBALKEY\n",
                        "rw-------");

        // when
        Result result = issue(Map.of("CLOUDFLARE_CREDENTIALS_FILE", file.toString()), "staging");

        // then
        assertThat(result.exitCode()).isEqualTo(2);
        assertThat(result.output()).contains("전역 API 키");
        assertThat(result.calls()).isEmpty();
    }

    @Test
    void 스테이징_발급은_staging_옵션과_별도_인증서_이름을_쓴다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then: 같은 이름이면 나중에 운영 발급이 스테이징 인증서를 "아직 갱신 시기가 아니다"라며 그대로 둔다
        assertThat(result.exitCode()).isZero();
        String certonly = certonly(result);
        assertThat(certonly).contains("--staging").contains("--cert-name " + DOMAIN + "-staging");
    }

    @Test
    void 운영_발급은_staging_옵션_없이_도메인_이름으로_발급한다() throws Exception {
        // when
        Result result = issue(Map.of(), "production");

        // then
        assertThat(result.exitCode()).isZero();
        String certonly = certonly(result);
        assertThat(certonly)
                .doesNotContain("--staging")
                .contains("--cert-name " + DOMAIN + " ")
                .contains("-d " + DOMAIN);
        assertThat(certonly).doesNotContain("-staging");
    }

    @Test
    void 운영_발급은_공개_인증서_로그에_남는다고_알린다() throws Exception {
        // when
        Result result = issue(Map.of(), "production");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).contains("인증서 투명성");
    }

    @Test
    void certbot에는_DNS_검증과_자격_증명_경로와_배포_훅과_비대화_옵션을_넘긴다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(certonly(result))
                .contains("--dns-cloudflare ")
                .contains("--dns-cloudflare-credentials /run/secrets/cloudflare.ini")
                .contains("--non-interactive")
                .contains("--agree-tos")
                .contains("--email " + EMAIL)
                .contains("--deploy-hook sh /hooks/deploy-hook.sh");
    }

    @Test
    void compose의_certbot_서비스를_tls_profile로_일회성_실행한다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(certonly(result))
                .startsWith("docker compose --profile tls run --rm certbot certonly");
    }

    @Test
    void 토큰_값은_docker_인자와_출력에_나타나지_않는다() throws Exception {
        // when
        Result result = issue(Map.of(), "production");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).doesNotContain(TOKEN);
        assertThat(String.join("\n", result.calls())).doesNotContain(TOKEN);
        assertThat(String.join("\n", result.env())).doesNotContain(TOKEN);
    }

    @Test
    void 토큰_파일_경로는_compose가_읽도록_환경변수로_넘긴다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.env())
                .contains(
                        "CLOUDFLARE_CREDENTIALS_FILE="
                                + temp.resolve("default").resolve("cloudflare.ini"));
    }

    @Test
    void certbot이_실패하면_1로_끝나고_인증서_목록을_보이지_않는다() throws Exception {
        // when
        Result result = issue(Map.of("FAKE_CERTBOT_FAIL", "1"), "staging");

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.calls()).noneMatch(call -> call.contains(" certificates"));
    }

    @Test
    void 성공하면_발급된_인증서_목록을_보인다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).anyMatch(call -> call.contains("certbot certificates"));
        assertThat(result.output()).contains("Certificate Name: fake");
    }

    @Test
    void 운영_발급이_끝나면_볼륨의_인증서를_점검한다() throws Exception {
        // when
        Result result = issue(Map.of(), "production");

        // then: 훅이 볼륨에 넣었는지, 쓸 만한지(만료일, 키 짝, 이름)를 진짜 certbot 이미지의 openssl로 본다
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls())
                .anyMatch(call ->
                        call.startsWith("docker compose --profile tls run --rm")
                                && call.contains("--entrypoint sh certbot /hooks/check-cert.sh"));
    }

    @Test
    void 점검에_실패하면_1로_끝난다() throws Exception {
        // when
        Result result = issue(Map.of("FAKE_CHECK_FAIL", "1"), "production");

        // then
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @Test
    void 스테이징_발급은_볼륨에_넣지_않으므로_점검하지_않는다() throws Exception {
        // when
        Result result = issue(Map.of(), "staging");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.calls()).noneMatch(call -> call.contains("check-cert.sh"));
    }

    @Test
    void 점검에는_도메인_이름을_넘겨서_이름까지_확인하게_한다() throws Exception {
        // when
        Result result = issue(Map.of(), "production");

        // then
        assertThat(result.calls())
                .anyMatch(call ->
                        call.contains("check-cert.sh") && call.contains("-e TLS_DOMAIN=" + DOMAIN));
    }

    // ---- deploy-hook.sh ----

    @Test
    void 발급된_인증서와_키를_볼륨에_복사하고_권한을_맞춘다() throws Exception {
        // given
        Path lineage = lineage(DOMAIN, CHAIN, KEY);
        Path certs = Files.createDirectories(temp.resolve("certs"));

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(certs.resolve("fullchain.pem"))).isEqualTo(CHAIN);
        assertThat(Files.readString(certs.resolve("privkey.pem"))).isEqualTo(KEY);
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(certs.resolve("fullchain.pem"))))
                .isEqualTo("rw-r--r--");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(certs.resolve("privkey.pem"))))
                .as("개인 키는 소유자만 읽는다")
                .isEqualTo("rw-------");
    }

    @Test
    void certbot의_live_링크도_따라가서_원본_내용을_복사한다() throws Exception {
        // given: certbot의 live 폴더 파일은 archive의 실제 파일을 가리키는 링크다
        Path lineage = lineage(DOMAIN, CHAIN, KEY);
        Path certs = Files.createDirectories(temp.resolve("certs"));

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(Files.isSymbolicLink(lineage.resolve("fullchain.pem")))
                .as("시험 준비가 링크를 만들었다")
                .isTrue();
        assertThat(result.exitCode()).isZero();
        assertThat(Files.isSymbolicLink(certs.resolve("fullchain.pem")))
                .as("볼륨에는 링크가 아니라 파일")
                .isFalse();
        assertThat(Files.readString(certs.resolve("fullchain.pem"))).isEqualTo(CHAIN);
    }

    @Test
    void 기존_파일을_바꾸고_임시_파일을_남기지_않는다() throws Exception {
        // given
        Path lineage = lineage(DOMAIN, CHAIN, KEY);
        Path certs = Files.createDirectories(temp.resolve("certs"));
        Files.writeString(certs.resolve("fullchain.pem"), "OLD-CHAIN");
        Files.writeString(certs.resolve("privkey.pem"), "OLD-KEY");

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(Files.readString(certs.resolve("fullchain.pem"))).isEqualTo(CHAIN);
        assertThat(Files.readString(certs.resolve("privkey.pem"))).isEqualTo(KEY);
        try (Stream<Path> files = Files.list(certs)) {
            assertThat(files.map(path -> path.getFileName().toString()).sorted())
                    .as("볼륨에 남은 파일(숨김 임시 파일 포함)")
                    .containsExactly("fullchain.pem", "privkey.pem");
        }
    }

    @Test
    void RENEWED_LINEAGE가_없으면_1로_끝난다() throws Exception {
        // given
        Path certs = Files.createDirectories(temp.resolve("certs"));

        // when
        HookResult result = hook(null, certs);

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains("RENEWED_LINEAGE");
    }

    @Test
    void 키가_없으면_기존_인증서를_건드리지_않고_1로_끝난다() throws Exception {
        // given
        Path lineage = lineage(DOMAIN, CHAIN, KEY);
        Files.delete(lineage.resolve("privkey.pem"));
        Path certs = Files.createDirectories(temp.resolve("certs"));
        Files.writeString(certs.resolve("fullchain.pem"), "OLD-CHAIN");
        Files.writeString(certs.resolve("privkey.pem"), "OLD-KEY");

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(Files.readString(certs.resolve("fullchain.pem")))
                .as("인증서만 새 것으로 바뀌면 키와 짝이 안 맞는다")
                .isEqualTo("OLD-CHAIN");
        assertThat(Files.readString(certs.resolve("privkey.pem"))).isEqualTo("OLD-KEY");
    }

    @Test
    void 키가_비어_있으면_기존_인증서를_건드리지_않고_1로_끝난다() throws Exception {
        // given
        Path lineage = lineage(DOMAIN, CHAIN, "");
        Path certs = Files.createDirectories(temp.resolve("certs"));
        Files.writeString(certs.resolve("fullchain.pem"), "OLD-CHAIN");
        Files.writeString(certs.resolve("privkey.pem"), "OLD-KEY");

        // when
        HookResult result = hook(lineage, certs);

        // then: 빈 키를 넣으면 nginx가 다음 재로드에서 뜨지 못한다
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(Files.readString(certs.resolve("fullchain.pem"))).isEqualTo("OLD-CHAIN");
        assertThat(Files.readString(certs.resolve("privkey.pem"))).isEqualTo("OLD-KEY");
    }

    @Test
    void 스테이징_인증서는_볼륨에_넣지_않는다() throws Exception {
        // given: 스테이징 인증서는 브라우저와 Cloudflare가 믿지 않아서 nginx가 내주면 Full (strict)가 거절한다
        Path lineage = lineage(DOMAIN + "-staging", CHAIN, KEY);
        Path certs = Files.createDirectories(temp.resolve("certs"));

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(result.exitCode()).isZero();
        try (Stream<Path> files = Files.list(certs)) {
            assertThat(files).as("볼륨에 들어간 파일").isEmpty();
        }
    }

    @Test
    void 키_내용을_출력하지_않는다() throws Exception {
        // given
        Path lineage = lineage(DOMAIN, CHAIN, KEY);
        Path certs = Files.createDirectories(temp.resolve("certs"));

        // when
        HookResult result = hook(lineage, certs);

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.output())
                .doesNotContain("KEY-CONTENT-DO-NOT-PRINT")
                .doesNotContain("PRIVATE KEY");
    }

    // ---- 도우미 ----

    private record Result(int exitCode, String output, List<String> calls, List<String> env) {}

    private record HookResult(int exitCode, String output) {}

    private Result issue(Map<String, String> overrides, String... args)
            throws IOException, InterruptedException {
        Path state = Files.createDirectories(temp.resolve("state"));
        Files.writeString(state.resolve("calls.log"), "");
        Files.writeString(state.resolve("env.log"), "");

        List<String> command = new ArrayList<>();
        command.add("bash");
        command.add(RepositoryFiles.root().resolve("ops/tls/issue-cert.sh").toString());
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        configure(builder.environment(), state, overrides);

        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("issue-cert.sh가 60초 안에 끝나야 한다").isTrue();
        return new Result(
                run.exitCode(),
                run.output(),
                Files.readAllLines(state.resolve("calls.log")),
                Files.readAllLines(state.resolve("env.log")));
    }

    private void configure(Map<String, String> env, Path state, Map<String, String> overrides)
            throws IOException {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        install(bin.resolve("docker"), FAKE_DOCKER);
        Path token =
                credentials(
                        temp.resolve("default"),
                        "dns_cloudflare_api_token = " + TOKEN + "\n",
                        "rw-------");
        // 개발자의 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다.
        env.keySet()
                .removeIf(name ->
                        name.startsWith("TLS_")
                                || name.startsWith("CLOUDFLARE_")
                                || name.startsWith("FAKE_")
                                || name.startsWith("COMPOSE_"));
        env.put("PATH", bin + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", state.toString());
        env.put("TLS_DOMAIN", DOMAIN);
        env.put("TLS_EMAIL", EMAIL);
        env.put("CLOUDFLARE_CREDENTIALS_FILE", token.toString());
        env.putAll(overrides);
    }

    private static String certonly(Result result) {
        return result.calls().stream()
                .filter(call -> call.contains(" certonly "))
                .findFirst()
                .orElse("(certonly 호출 없음: 호출 기록 " + result.calls() + ")");
    }

    private static Path credentials(Path dir, String content, String permissions)
            throws IOException {
        Path file =
                Files.writeString(Files.createDirectories(dir).resolve("cloudflare.ini"), content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions));
        return file;
    }

    private static void install(Path file, String content) throws IOException {
        Files.writeString(file, content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    // certbot이 만드는 모양: archive/<이름>/에 실제 파일, live/<이름>/에 그것을 가리키는 링크
    private Path lineage(String name, String chain, String key) throws IOException {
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
        return live;
    }

    private HookResult hook(Path lineage, Path certs) throws IOException, InterruptedException {
        ProcessBuilder builder =
                new ProcessBuilder(
                                "sh",
                                RepositoryFiles.root().resolve("ops/tls/deploy-hook.sh").toString())
                        .redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(name -> name.startsWith("RENEWED_") || "CERTS_DIR".equals(name));
        if (lineage != null) {
            env.put("RENEWED_LINEAGE", lineage.toString());
        }
        env.put("CERTS_DIR", certs.toString());
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).as("deploy-hook.sh가 30초 안에 끝나야 한다").isTrue();
        return new HookResult(run.exitCode(), run.output());
    }
}
