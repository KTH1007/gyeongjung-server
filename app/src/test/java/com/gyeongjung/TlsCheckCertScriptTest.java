package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// nginx가 읽을 인증서 두 파일이 쓸 만한지 보는 점검(ops/tls/check-cert.sh)의 약속을 지킨다. 호스트의 진짜 openssl로 인증서를 만들어 확인한다.
// 컨테이너 안(진짜 certbot 이미지)에서의 동작은 서버나 이미지에서 따로 확인한다.
class TlsCheckCertScriptTest {

    private static final String DOMAIN = "api.example.com";

    @TempDir Path temp;

    private record Result(int exitCode, String output) {}

    @Test
    void 만료까지_여유가_있고_키가_짝이고_이름이_맞으면_통과한다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 30);

        // when
        Result result = check(certs, Map.of("TLS_DOMAIN", DOMAIN));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).contains("OK");
    }

    @Test
    void 파일이_없으면_실패한다() throws Exception {
        // given
        Path certs = Files.createDirectories(temp.resolve("empty"));

        // when
        Result result = check(certs, Map.of());

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains("fullchain.pem").contains("privkey.pem");
    }

    @Test
    void 키가_비어_있으면_실패한다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 30);
        Files.writeString(certs.resolve("privkey.pem"), "");

        // when
        Result result = check(certs, Map.of());

        // then
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @Test
    void 인증서가_아닌_내용이면_실패한다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 30);
        Files.writeString(certs.resolve("fullchain.pem"), "garbage");

        // when
        Result result = check(certs, Map.of());

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains("인증서가 아니다");
    }

    @Test
    void 만료까지_기준보다_적게_남았으면_실패한다() throws Exception {
        // given: 14일 미만이면 배포 직후 만료 임박 알림이 바로 울린다
        Path certs = certificate(DOMAIN, 2);

        // when
        Result result = check(certs, Map.of());

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains("14일");
    }

    @Test
    void 기준_일수는_MIN_DAYS로_바꿀_수_있다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 2);

        // when
        Result result = check(certs, Map.of("MIN_DAYS", "1"));

        // then
        assertThat(result.exitCode()).isZero();
    }

    @Test
    void 키가_인증서와_짝이_아니면_실패한다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 30);
        Path other = certificate(DOMAIN, 30, "other");
        Files.copy(
                other.resolve("privkey.pem"),
                certs.resolve("privkey.pem"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        // when
        Result result = check(certs, Map.of());

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains("짝");
    }

    @Test
    void 인증서에_기대한_도메인_이름이_없으면_실패한다() throws Exception {
        // given
        Path certs = certificate("other.example.com", 30);

        // when
        Result result = check(certs, Map.of("TLS_DOMAIN", DOMAIN));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.output()).contains(DOMAIN);
    }

    @Test
    void 도메인_이름은_접미사만_같아도_통과시키지_않는다() throws Exception {
        // given: api.example.com.evil.test 같은 이름을 api.example.com으로 착각하지 않는다
        Path certs = certificate(DOMAIN + ".evil.test", 30);

        // when
        Result result = check(certs, Map.of("TLS_DOMAIN", DOMAIN));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
    }

    @Test
    void 키_내용을_출력하지_않는다() throws Exception {
        // given
        Path certs = certificate(DOMAIN, 30);
        String key = Files.readString(certs.resolve("privkey.pem"));
        String body =
                key.lines().filter(line -> !line.startsWith("-----")).findFirst().orElseThrow();

        // when
        Result result = check(certs, Map.of("TLS_DOMAIN", DOMAIN));

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.output()).doesNotContain(body).doesNotContain("PRIVATE KEY");
    }

    // ---- 도우미 ----

    private Result check(Path certs, Map<String, String> env)
            throws IOException, InterruptedException {
        ProcessBuilder builder =
                new ProcessBuilder(
                                "sh",
                                RepositoryFiles.root().resolve("ops/tls/check-cert.sh").toString())
                        .redirectErrorStream(true);
        builder.environment()
                .keySet()
                .removeIf(name ->
                        "MIN_DAYS".equals(name)
                                || "TLS_DOMAIN".equals(name)
                                || "CERTS_DIR".equals(name));
        builder.environment().put("CERTS_DIR", certs.toString());
        builder.environment().putAll(env);
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).as("check-cert.sh가 30초 안에 끝나야 한다").isTrue();
        return new Result(run.exitCode(), run.output());
    }

    private Path certificate(String name, int days) throws IOException, InterruptedException {
        return certificate(name, days, "certs-" + name + "-" + days);
    }

    private Path certificate(String name, int days, String directory)
            throws IOException, InterruptedException {
        Path dir = Files.createDirectories(temp.resolve(directory));
        List<String> command =
                new ArrayList<>(
                        List.of(
                                "openssl",
                                "req",
                                "-x509",
                                "-newkey",
                                "rsa:2048",
                                "-nodes",
                                "-days",
                                String.valueOf(days),
                                "-subj",
                                "/CN=" + name,
                                "-addext",
                                "subjectAltName=DNS:" + name,
                                "-keyout",
                                dir.resolve("privkey.pem").toString(),
                                "-out",
                                dir.resolve("fullchain.pem").toString()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue())
                .as("시험용 인증서를 만들지 못했다(호스트에 openssl이 필요하다): %s", output)
                .isZero();
        return dir;
    }
}
