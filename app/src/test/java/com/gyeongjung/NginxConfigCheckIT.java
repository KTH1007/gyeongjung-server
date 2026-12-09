package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.BindMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.StartupCheckStrategy;
import org.testcontainers.utility.DockerImageName;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 설정을 잘못 고쳐 nginx가 못 뜨는 실수를 배포 전에 CI에서 걸러낸다(#75). verify.sh는 CI가 돌리지 않으므로 nginx가 설정을 읽는 것까지는
// 여기서 확인한다. 이미지, 환경변수, 마운트는 compose의 nginx 서비스에서 읽어 운영과 어긋나지 않게 한다.
// 서버 .env의 값과 서버의 인증서 파일은 CI가 볼 수 없다. 그 오류는 배포한 뒤에야 드러난다(docs/deploy.md).
class NginxConfigCheckIT {

    private static final String CERTS_PATH = "/etc/nginx/certs";
    private static final Pattern DEFAULT_VALUE = Pattern.compile("^\\$\\{[A-Z_]+:-(.*)}$");

    // 기본 일회성 전략은 종료 코드가 0이 아니면 시작 실패로 예외를 던져서, 거절된 설정의 출력을 읽을 수 없다.
    private static final StartupCheckStrategy UNTIL_EXITED =
            new StartupCheckStrategy() {
                @Override
                public StartupStatus checkStartupState(DockerClient client, String containerId) {
                    return Boolean.TRUE.equals(getCurrentState(client, containerId).getRunning())
                            ? StartupStatus.NOT_YET_KNOWN
                            : StartupStatus.SUCCESSFUL;
                }
            };

    private static Path certs;

    @BeforeAll
    static void 시험용_인증서를_만든다(@TempDir Path directory) throws Exception {
        // nginx는 인증서와 키가 짝이 맞는지까지 읽어서 확인하므로 빈 파일로는 시험할 수 없다.
        Process process =
                new ProcessBuilder(
                                "bash",
                                RepositoryFiles.root()
                                        .resolve("ops/nginx/test/make-test-cert.sh")
                                        .toString(),
                                directory.toString())
                        .redirectErrorStream(true)
                        .start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).as(output).isZero();
        certs = directory;
    }

    @Test
    @Timeout(120)
    void 운영_설정은_기본값으로_nginx_t를_통과한다() throws Exception {
        // when
        Result result = nginxTest(Map.of(), Map.of());

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("test is successful");
    }

    @ParameterizedTest
    @ValueSource(strings = {"on", "optional", "off"})
    @Timeout(120)
    void 클라이언트_인증_모드는_세_값_모두_nginx_t를_통과한다(String mode) throws Exception {
        // when
        Result result = nginxTest(Map.of("AOP_VERIFY", mode), Map.of());

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
    }

    @Test
    @Timeout(120)
    void 클라이언트_인증_모드에_없는_값이면_nginx_t가_거절한다() throws Exception {
        // when
        Result result = nginxTest(Map.of("AOP_VERIFY", "maybe"), Map.of());

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("invalid value \"maybe\"");
    }

    @Test
    @Timeout(120)
    void 템플릿의_지시어_이름이_틀리면_nginx_t가_거절한다(@TempDir Path broken) throws Exception {
        // given
        Path templates = RepositoryFiles.root().resolve("ops/nginx/templates");
        String template = Files.readString(templates.resolve("default.conf.template"));
        assertThat(template).contains("proxy_pass http://api;");
        Files.writeString(
                broken.resolve("default.conf.template"),
                template.replace("proxy_pass http://api;", "proxy_pas http://api;"));

        // when
        Result result = nginxTest(Map.of(), Map.of("/etc/nginx/templates", broken));

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("unknown directive \"proxy_pas\"");
    }

    @Test
    @Timeout(120)
    void 믿는_CA_파일이_깨져_있으면_nginx_t가_거절한다(@TempDir Path broken) throws Exception {
        // given
        Path ca = broken.resolve("origin-pull-ca.pem");
        Files.writeString(ca, "인증서가 아닌 내용\n");

        // when
        Result result = nginxTest(Map.of(), Map.of("/etc/nginx/origin-pull-ca.pem", ca));

        // then
        assertThat(result.exitCode()).isNotZero();
        assertThat(result.output()).contains("origin-pull-ca.pem");
    }

    @SuppressWarnings("unchecked")
    private static Result nginxTest(
            Map<String, String> environmentOverrides, Map<String, Path> mountOverrides)
            throws IOException {
        Map<String, Object> service = nginxService();
        Map<String, String> env = new LinkedHashMap<>();
        ((Map<String, Object>) service.get("environment"))
                .forEach((name, value) -> env.put(name, withDefault(String.valueOf(value))));
        env.putAll(environmentOverrides);

        try (GenericContainer<?> nginx =
                new GenericContainer<>(DockerImageName.parse((String) service.get("image")))) {
            env.forEach(nginx::withEnv);
            for (String volume : (List<String>) service.get("volumes")) {
                String[] parts = volume.split(":");
                String target = parts[1];
                // 인증서 감시 스크립트는 설정이 아니라 nginx를 계속 띄워 두는 보조 프로세스를 시작한다.
                if (target.startsWith("/docker-entrypoint.d/")) {
                    continue;
                }
                Path source =
                        mountOverrides.containsKey(target)
                                ? mountOverrides.get(target)
                                : parts[0].startsWith("./")
                                        ? RepositoryFiles.root().resolve(parts[0].substring(2))
                                        : testCertificates(target);
                nginx.withFileSystemBind(source.toString(), target, BindMode.READ_ONLY);
            }
            // 공식 이미지의 entrypoint가 템플릿을 채운 뒤 이 명령을 실행하고, 실행이 끝나면 컨테이너도 끝난다.
            nginx.withCommand("nginx", "-t").withStartupCheckStrategy(UNTIL_EXITED);
            nginx.start();
            return new Result(
                    nginx.getCurrentContainerInfo().getState().getExitCodeLong(), nginx.getLogs());
        }
    }

    private static Path testCertificates(String target) {
        assertThat(target).isEqualTo(CERTS_PATH);
        return certs;
    }

    // 기본값 없는 `${이름}`이 나오면 이 시험이 값을 몰라서 멈춘다.
    private static String withDefault(String value) {
        if (!value.startsWith("${")) {
            return value;
        }
        Matcher matcher = DEFAULT_VALUE.matcher(value);
        assertThat(matcher.matches()).as("기본값 없는 환경변수: " + value).isTrue();
        return matcher.group(1);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nginxService() throws IOException {
        Map<String, Object> root =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root().resolve("docker-compose.yml")));
        return (Map<String, Object>) ((Map<String, Object>) root.get("services")).get("nginx");
    }

    private record Result(long exitCode, String output) {}
}
