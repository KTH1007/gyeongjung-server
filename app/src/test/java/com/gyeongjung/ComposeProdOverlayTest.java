package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 서버(prod) compose가 다른 서비스와 같이 쓰는 호스트에서 우리 몫의 포트만 쓰는지 확인한다.
// 파일을 글자로 읽으면 !reset과 !override 같은 합치기 규칙이 반영되지 않아서 docker compose가 합친 최종 설정을 읽는다.
// !reset을 읽으려면 compose 2.24 이상이 필요하다.
class ComposeProdOverlayTest {

    // .env의 값이 섞이면 같은 시험이 사람마다 다르게 나오므로 환경 파일을 직접 만들어 넘긴다.
    private static final String REQUIRED_ENV =
            """
            DB_USERNAME=test
            DB_PASSWORD=test
            GRAFANA_ADMIN_PASSWORD=test
            """;

    // 서버 메모리를 다른 서비스와 나눠 쓰므로 우리 몫의 상한을 둔다. 올릴 때는 서버의 가용 메모리를 확인하고 올린다.
    private static final long MEMORY_BUDGET_BYTES = 6L * 1024 * 1024 * 1024;
    private static final long DRILL_MYSQL_MIN_BYTES = 1024L * 1024 * 1024;
    // 서버에서 잰 최고 사용량으로 정한 서비스별 최소 한도(MiB). 이보다 낮추려면 다시 재야 한다.
    private static final Map<String, Long> MIN_MEMORY_MIB =
            Map.of("grafana", 768L, "worker", 1024L, "backup", 256L);
    // .env.example에서 주석 처리된 예시 줄까지 포함해 서버 밖 백업 항목 이름을 뽑는다
    private static final Pattern OFFSITE_KEY =
            Pattern.compile("(?m)^#?\\s*(RCLONE_CONFIG_OFFSITE_[A-Z_]+)=");
    // 같은 서버의 다른 서비스는 기본 가중치(1024)를 쓰므로, 우리는 그보다 낮아야 CPU가 모자랄 때 양보한다.
    private static final int DEFAULT_CPU_SHARES = 1024;

    @Test
    void 서버_설정이_모든_주소에_여는_포트는_nginx의_443_하나뿐이다() throws IOException, InterruptedException {
        // given
        Map<String, Object> config = effectiveProdConfig("");

        // when
        List<String> exposed = new ArrayList<>();
        services(config)
                .forEach((name, service) ->
                        ports(service).stream()
                                .filter(port -> !"127.0.0.1".equals(port.get("host_ip")))
                                .forEach(port ->
                                        exposed.add(
                                                name
                                                        + " "
                                                        + port.get("target")
                                                        + "->"
                                                        + port.get("published"))));

        // then
        assertThat(exposed)
                .as(
                        "127.0.0.1이 아닌 곳에 열리는 포트. 이웃과 나눠 쓰는 서버라서 Cloudflare가 받는 nginx의 443(호스트 8443) 하나만 허용한다")
                .containsExactly("nginx 443->8443");
    }

    @Test
    void nginx는_인증서_볼륨을_읽기_전용으로_마운트한다() throws IOException, InterruptedException {
        // given
        Map<String, Object> nginx = services(effectiveProdConfig("")).get("nginx");

        // when
        Map<String, Object> certs =
                volumes(nginx).stream()
                        .filter(volume -> "/etc/nginx/certs".equals(volume.get("target")))
                        .findFirst()
                        .orElse(Map.of());

        // then
        assertThat(certs).as("/etc/nginx/certs 마운트").isNotEmpty();
        assertThat(certs).as("nginx는 인증서를 읽기만 한다").containsEntry("read_only", true);
    }

    @Test
    void 인증서_볼륨에_쓸_수_있는_서비스는_발급과_갱신_certbot뿐이다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        List<String> writers = new ArrayList<>();
        services.forEach((name, service) ->
                volumes(service).stream()
                        .filter(volume -> "tls-certs".equals(volume.get("source")))
                        .filter(volume -> !Boolean.TRUE.equals(volume.get("read_only")))
                        .forEach(volume -> writers.add(name)));

        // then
        assertThat(writers)
                .as("tls-certs를 쓰기 가능으로 마운트한 서비스")
                .containsExactlyInAnyOrder("certbot", "certbot-renew");
    }

    @Test
    void Cloudflare_토큰_파일은_발급과_갱신_certbot만_읽기_전용으로_마운트한다()
            throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        Map<String, Boolean> mounts = new LinkedHashMap<>();
        services.forEach((name, service) ->
                volumes(service).stream()
                        .filter(volume ->
                                "/run/secrets/cloudflare.ini".equals(volume.get("target")))
                        .forEach(volume ->
                                mounts.put(name, Boolean.TRUE.equals(volume.get("read_only")))));

        // then: 공개 포트를 받는 nginx가 DNS를 바꿀 수 있는 토큰을 가지면 안 된다
        assertThat(mounts)
                .as("토큰 파일을 마운트한 서비스와 읽기 전용 여부")
                .containsOnly(Map.entry("certbot", true), Map.entry("certbot-renew", true));
    }

    @Test
    void letsencrypt_상태_볼륨은_발급과_갱신_certbot만_마운트한다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        List<String> users = new ArrayList<>();
        services.forEach((name, service) ->
                volumes(service).stream()
                        .filter(volume -> "letsencrypt".equals(volume.get("source")))
                        .forEach(volume -> users.add(name)));

        // then: 계정 키와 갱신 설정이 들어 있다
        assertThat(users).containsExactlyInAnyOrder("certbot", "certbot-renew");
    }

    @Test
    void 어느_서비스도_도커_소켓을_마운트하지_않는다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        List<String> mounting = new ArrayList<>();
        services.forEach((name, service) ->
                volumes(service).stream()
                        .filter(volume ->
                                String.valueOf(volume.get("source")).contains("docker.sock"))
                        .forEach(volume -> mounting.add(name)));

        // then: 소켓을 받은 컨테이너는 서버 전체를 다룰 수 있다
        assertThat(mounting).isEmpty();
    }

    @Test
    void certbot_이미지는_버전_태그로_고정한다() throws IOException, InterruptedException {
        // given
        Map<String, Object> certbot = services(effectiveProdConfig("")).get("certbot");

        // when
        String image = String.valueOf(certbot == null ? null : certbot.get("image"));

        // then
        assertThat(image).matches("certbot/dns-cloudflare:v\\d+\\.\\d+\\.\\d+");
    }

    @Test
    void 갱신_컨테이너는_서버_설정에서_항상_뜨고_발급_서비스는_필요할_때만_돈다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        Map<String, Object> renew = services.get("certbot-renew");
        Map<String, Object> issue = services.get("certbot");

        // then
        assertThat(renew).as("certbot-renew 서비스").isNotNull();
        assertThat(renew).doesNotContainKey("profiles").containsEntry("restart", "unless-stopped");
        assertThat(issue.get("profiles")).isEqualTo(List.of("tls"));
    }

    @Test
    void 발급_서비스는_인증서_점검_스크립트를_읽기_전용으로_마운트한다() throws IOException, InterruptedException {
        // given
        Map<String, Object> certbot = services(effectiveProdConfig("")).get("certbot");

        // when
        Map<String, Object> check =
                volumes(certbot).stream()
                        .filter(volume -> "/hooks/check-cert.sh".equals(volume.get("target")))
                        .findFirst()
                        .orElse(Map.of());

        // then
        assertThat(check).as("점검 스크립트 마운트").isNotEmpty();
        assertThat(check).containsEntry("read_only", true);
    }

    @Test
    void 갱신_컨테이너는_발급과_같은_이미지와_같은_경로를_쓴다() throws IOException, InterruptedException {
        // given: 갱신 설정은 발급 때 certbot이 볼륨에 적어 둔다. 그 안의 훅과 토큰 파일 경로, 이미지 버전이 같아야 갱신이 된다
        Map<String, Map<String, Object>> services = services(effectiveProdConfig(""));

        // when
        Map<String, Object> issue = services.get("certbot");
        Map<String, Object> renew = services.get("certbot-renew");

        // then
        assertThat(renew).as("certbot-renew 서비스").isNotNull();
        assertThat(renew.get("image")).isEqualTo(issue.get("image"));
        for (String target :
                List.of(
                        "/run/secrets/cloudflare.ini",
                        "/hooks/deploy-hook.sh",
                        "/etc/letsencrypt",
                        "/certs")) {
            assertThat(targets(renew)).as("갱신 컨테이너의 마운트 대상").contains(target);
            assertThat(targets(issue)).as("발급 서비스의 마운트 대상").contains(target);
        }
    }

    @Test
    void blackbox는_서버_설정에서_항상_뜨고_포트를_열지_않고_버전_태그로_고정한다() throws IOException, InterruptedException {
        // given
        Map<String, Object> blackbox = services(effectiveProdConfig("")).get("blackbox");

        // when
        Object image = blackbox == null ? null : blackbox.get("image");

        // then
        assertThat(blackbox).as("blackbox 서비스").isNotNull();
        assertThat(blackbox)
                .doesNotContainKey("profiles")
                .containsEntry("restart", "unless-stopped");
        assertThat(ports(blackbox)).isEmpty();
        assertThat(String.valueOf(image)).matches("prom/blackbox-exporter:v\\d+\\.\\d+\\.\\d+");
    }

    @Test
    void nginx는_인증서_파일이_바뀌면_재로드하는_감시_스크립트를_마운트한다() throws IOException, InterruptedException {
        // given
        Map<String, Object> nginx = services(effectiveProdConfig("")).get("nginx");

        // when
        Map<String, Object> watcher =
                volumes(nginx).stream()
                        .filter(volume ->
                                "/docker-entrypoint.d/40-reload-on-cert-change.sh"
                                        .equals(volume.get("target")))
                        .findFirst()
                        .orElse(Map.of());
        Object environment = nginx.get("environment");

        // then
        assertThat(watcher).as("감시 스크립트 마운트").isNotEmpty();
        assertThat(watcher).containsEntry("read_only", true);
        assertThat(String.valueOf(environment)).contains("CERT_RELOAD_INTERVAL");
    }

    @Test
    void 서버가_공개하는_호스트_포트는_모두_사전_점검의_기본_포트에_들어_있다() throws IOException, InterruptedException {
        // given: 서버 .env는 Prometheus를 9091로 둔다(기본 9090은 같은 서버의 다른 서비스와 겹칠 수 있다)
        Map<String, Object> config = effectiveProdConfig("PROMETHEUS_HOST_PORT=9091\n");
        String script = Files.readString(RepositoryRoot.path().resolve("ops/preflight.sh"));
        Matcher defaults =
                Pattern.compile("ports=\\$\\{PREFLIGHT_PORTS:-\"([^\"]*)\"\\}").matcher(script);
        assertThat(defaults.find()).as("preflight.sh의 PREFLIGHT_PORTS 기본값").isTrue();
        Set<String> checked = new HashSet<>(List.of(defaults.group(1).trim().split("\\s+")));

        // when
        Set<String> published = new TreeSet<>();
        services(config)
                .values()
                .forEach(service ->
                        ports(service)
                                .forEach(port ->
                                        published.add(String.valueOf(port.get("published")))));

        // then
        assertThat(checked).as("배포 전에 비어 있는지 보는 포트").containsAll(published);
    }

    @Test
    void Prometheus_호스트_포트는_환경변수로_바꿀_수_있고_비우면_9090이다() throws IOException, InterruptedException {
        // given
        Map<String, Object> overridden = effectiveProdConfig("PROMETHEUS_HOST_PORT=9091\n");
        Map<String, Object> defaulted = effectiveProdConfig("");

        // when & then
        assertThat(publishedPort(overridden, "prometheus")).isEqualTo("9091");
        assertThat(publishedPort(defaulted, "prometheus")).isEqualTo("9090");
    }

    @Test
    void 배포할_이미지는_환경변수로_바꿀_수_있고_비우면_로컬_이미지를_쓴다() throws IOException, InterruptedException {
        // given
        String app = "ghcr.io/example/gyeongjung-server:abc1234";
        String backup = "ghcr.io/example/gyeongjung-backup:abc1234";
        Map<String, Object> deployed =
                effectiveProdConfig("APP_IMAGE=" + app + "\nBACKUP_IMAGE=" + backup + "\n");
        Map<String, Object> local = effectiveProdConfig("");

        // when & then
        assertThat(services(deployed).get("worker")).containsEntry("image", app);
        assertThat(services(deployed).get("backup")).containsEntry("image", backup);
        assertThat(services(local).get("worker")).containsEntry("image", "gyeongjung-server");
        assertThat(services(local).get("backup")).containsEntry("image", "gyeongjung-backup");
    }

    @Test
    void 서버에서_뜨는_모든_서비스에_메모리_한도가_있다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        List<String> unlimited =
                services.entrySet().stream()
                        .filter(entry -> !entry.getValue().containsKey("mem_limit"))
                        .map(Map.Entry::getKey)
                        .toList();

        // then
        assertThat(services).as("서버에서 뜨는 서비스가 있어야 한다").isNotEmpty();
        assertThat(unlimited).as("mem_limit이 없는 서비스").isEmpty();
    }

    @Test
    void 메모리_한도의_합은_상한_이하이다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        long total =
                services.values().stream()
                        .mapToLong(service -> bytes(service.get("mem_limit")) * replicas(service))
                        .sum();

        // then
        assertThat(total)
                .as("서버에서 뜨는 서비스의 mem_limit 합(바이트)")
                .isLessThanOrEqualTo(MEMORY_BUDGET_BYTES);
    }

    @Test
    void 복원_리허설용_MySQL은_tmpfs를_합쳐도_초기화가_끝날_메모리를_가진다() throws IOException, InterruptedException {
        // given: tmpfs에 쓴 데이터는 컨테이너 메모리 한도에 합산된다.
        // 서버에서 512m는 MySQL 초기화(약 635MiB)에 모자라 리허설이 뜨지 않았다. 768m는 통과하고, 여유를 두어 1g로 둔다.
        Map<String, Object> drill = services(effectiveProdConfig("")).get("drill-mysql");

        // when
        long limit = bytes(drill.get("mem_limit"));

        // then
        assertThat(drill).containsKey("tmpfs");
        assertThat(limit)
                .as("drill-mysql의 mem_limit(바이트)")
                .isGreaterThanOrEqualTo(DRILL_MYSQL_MIN_BYTES);
    }

    // 안내한 항목이 backup 서비스에 전달되지 않으면 값을 넣어도 적용되지 않는다. REGION이 이렇게 문서에만 있었다(2026-11-30).
    @Test
    void 환경_예시가_안내하는_서버_밖_백업_항목은_backup_서비스에_모두_전달된다() throws IOException, InterruptedException {
        // given
        Set<String> guided = new TreeSet<>();
        Matcher matcher =
                OFFSITE_KEY.matcher(
                        Files.readString(RepositoryFiles.root().resolve(".env.example")));
        while (matcher.find()) {
            guided.add(matcher.group(1));
        }
        Map<String, Object> backup = services(effectiveProdConfig("")).get("backup");

        // when
        Set<String> passed = environmentKeys(backup);

        // then
        assertThat(guided).as(".env.example이 안내하는 서버 밖 백업 항목").hasSizeGreaterThanOrEqualTo(5);
        assertThat(passed).as("backup 서비스가 받는 환경변수").containsAll(guided);
    }

    // 운영 알림(#10)은 Grafana, backup과 같은 웹훅으로 간다. 빠지면 worker 알림이 로그로만 남아 아무도 모른다.
    @Test
    void worker는_운영_알림용_디스코드_웹훅을_받는다() throws IOException, InterruptedException {
        // given
        Map<String, Object> worker = services(effectiveProdConfig("")).get("worker");

        // when
        Set<String> passed = environmentKeys(worker);

        // then
        assertThat(passed).contains("DISCORD_WEBHOOK_URL");
    }

    @Test
    void api는_복제본이_2개이고_호스트_포트를_열지_않는다() throws IOException, InterruptedException {
        // given
        Map<String, Object> api = services(effectiveProdConfig("")).get("api");

        // when & then
        assertThat(api).as("서버에서 뜨는 api 서비스").isNotNull().doesNotContainKey("profiles");
        assertThat(api.get("deploy")).isEqualTo(Map.of("replicas", 2));
        assertThat(ports(api)).as("밖에서는 nginx를 거쳐서만 들어온다").isEmpty();
    }

    @Test
    void api는_외부_API_키와_디스코드_웹훅을_받지_않는다() throws IOException, InterruptedException {
        // given
        Map<String, Object> api = services(effectiveProdConfig("")).get("api");

        // when
        Set<String> passed = environmentKeys(api);

        // then
        assertThat(passed)
                .contains("APP_ROLE", "DB_URL")
                .doesNotContain("SEOUL_KEY", "HOLIDAY_KEY", "KRIC_KEY", "DISCORD_WEBHOOK_URL");
    }

    // .env에 키가 있어도 여기서 넘기지 않으면 worker가 뜨지 못한다.
    @Test
    void worker는_외부_API_키를_받는다() throws IOException, InterruptedException {
        // given
        Map<String, Object> worker = services(effectiveProdConfig("")).get("worker");

        // when & then
        assertThat(environmentKeys(worker)).contains("SEOUL_KEY", "HOLIDAY_KEY", "KRIC_KEY");
    }

    // 롤링 교체(ops/rolling.sh)는 compose에 적힌 헬스체크만 읽고, 이미지의 HEALTHCHECK는 보지 못한다.
    @Test
    void api의_헬스체크는_compose에_적혀_있다() throws IOException, InterruptedException {
        // given
        Map<String, Object> api = services(effectiveProdConfig("")).get("api");

        // when & then
        assertThat(api).containsKey("healthcheck");
    }

    // 대시보드를 열면 Grafana가 384MiB 한도를 넘어 강제 종료됐다(2026-11-30, 최고 380MiB, 익명 메모리만 325MiB).
    // worker는 JVM 힙 상한이 한도의 60%라서 부하가 걸리면 한도 근처까지 가고, backup은 데이터가 늘면 덤프와 업로드에 더 쓴다.
    @Test
    void 측정으로_정한_서비스별_최소_메모리_한도를_지킨다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        List<String> belowMinimum = new ArrayList<>();
        MIN_MEMORY_MIB.forEach((name, minimumMib) -> {
            long limit = bytes(services.get(name).get("mem_limit"));
            if (limit < minimumMib * 1024 * 1024) {
                belowMinimum.add(
                        name + " 한도 " + limit / (1024 * 1024) + "MiB < " + minimumMib + "MiB");
            }
        });

        // then
        assertThat(belowMinimum).as("최소 한도에 못 미치는 서비스").isEmpty();
    }

    @Test
    void 서버에서_뜨는_모든_서비스에_공통_보호_설정이_있다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        List<String> missing = new ArrayList<>();
        services.forEach((name, service) -> {
            if (!"500".equals(String.valueOf(service.get("oom_score_adj")))) {
                missing.add(name + " oom_score_adj");
            }
            if (!securityOptions(service).contains("no-new-privileges:true")) {
                missing.add(name + " no-new-privileges");
            }
        });

        // then
        assertThat(missing).as("공통 보호 설정이 빠진 서비스").isEmpty();
    }

    @Test
    void 우리가_만든_이미지의_서비스는_리눅스_권한을_모두_버린다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        List<String> ours =
                services.entrySet().stream()
                        .filter(entry ->
                                String.valueOf(entry.getValue().get("image"))
                                        .contains("gyeongjung-"))
                        .map(Map.Entry::getKey)
                        .toList();
        List<String> keeping =
                ours.stream()
                        .filter(name -> !List.of("ALL").equals(services.get(name).get("cap_drop")))
                        .toList();

        // then
        // 이미지 이름 규칙이 바뀌어 대상이 하나도 안 잡히면 아래 검사가 아무것도 확인하지 못하고 통과한다.
        assertThat(ours).contains("worker", "backup");
        assertThat(keeping).as("cap_drop: [ALL]이 없는 서비스").isEmpty();
    }

    @Test
    void CPU_가중치는_모든_서비스에_있고_다른_서비스의_기본값보다_낮다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when
        List<String> invalid =
                services.entrySet().stream()
                        .filter(entry ->
                                cpuShares(entry.getValue()) <= 0
                                        || cpuShares(entry.getValue()) >= DEFAULT_CPU_SHARES)
                        .map(Map.Entry::getKey)
                        .toList();

        // then
        assertThat(invalid).as("cpu_shares가 없거나 기본값(1024) 이상인 서비스").isEmpty();
    }

    @Test
    void CPU_가중치는_핵심_경로가_배경_작업보다_높다() throws IOException, InterruptedException {
        // given
        Map<String, Map<String, Object>> services = serverServices();

        // when & then
        assertThat(cpuShares(services.get("worker")))
                .as("수집(worker)은 놓치면 복구할 수 없고, 지표 저장(prometheus)은 잠깐 늦어도 된다")
                .isGreaterThan(cpuShares(services.get("prometheus")));
    }

    private static Map<String, Object> effectiveProdConfig(String extraEnv)
            throws IOException, InterruptedException {
        Path envFile = Files.createTempFile("compose-env", ".env");
        try {
            Files.writeString(envFile, REQUIRED_ENV + extraEnv);
            return new Yaml(new SafeConstructor(new LoaderOptions())).load(composeConfig(envFile));
        } finally {
            Files.deleteIfExists(envFile);
        }
    }

    private static String composeConfig(Path envFile) throws IOException, InterruptedException {
        Path errors = Files.createTempFile("compose-errors", ".txt");
        try {
            ProcessBuilder builder = new ProcessBuilder(composeCommand(envFile));
            // 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다. Compose는 --env-file보다 셸의 값을 먼저 쓴다.
            Set<String> controlled = valuesTheTestControls(envFile);
            builder.environment()
                    .keySet()
                    .removeIf(name -> name.startsWith("COMPOSE_") || controlled.contains(name));
            builder.redirectError(errors.toFile());
            ProcessOutput run = ProcessOutput.run(builder, 60);
            assertThat(run.finished() && run.exitCode() == 0)
                    .as("docker compose config가 실패했다: %s", Files.readString(errors))
                    .isTrue();
            return run.output();
        } finally {
            Files.deleteIfExists(errors);
        }
    }

    // 환경 파일에 적은 이름과, 파일에 없어도 기본값 시험이 비어 있어야 하는 이름들이다.
    private static Set<String> valuesTheTestControls(Path envFile) throws IOException {
        Set<String> names =
                new HashSet<>(
                        Set.of(
                                "PROMETHEUS_HOST_PORT",
                                "APP_IMAGE",
                                "BACKUP_IMAGE",
                                "CLOUDFLARE_CREDENTIALS_FILE"));
        for (String line : Files.readAllLines(envFile)) {
            if (line.contains("=")) {
                names.add(line.substring(0, line.indexOf('=')));
            }
        }
        return names;
    }

    private static List<String> composeCommand(Path envFile) {
        Path root = RepositoryRoot.path().toAbsolutePath().normalize();
        return List.of(
                "docker",
                "compose",
                "--env-file",
                envFile.toString(),
                "--project-directory",
                root.toString(),
                "-f",
                root.resolve("docker-compose.yml").toString(),
                "-f",
                root.resolve("docker-compose.prod.yml").toString(),
                "--profile",
                "*",
                "config");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> services(Map<String, Object> config) {
        return (Map<String, Map<String, Object>>) config.get("services");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> ports(Map<String, Object> service) {
        return (List<Map<String, Object>>) service.getOrDefault("ports", List.of());
    }

    private static List<String> targets(Map<String, Object> service) {
        return volumes(service).stream()
                .map(volume -> String.valueOf(volume.get("target")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> volumes(Map<String, Object> service) {
        return (List<Map<String, Object>>) service.getOrDefault("volumes", List.of());
    }

    private static String publishedPort(Map<String, Object> config, String service) {
        List<Map<String, Object>> ports = ports(services(config).get(service));
        assertThat(ports).as("%s 서비스에 공개 포트가 하나 있어야 한다", service).hasSize(1);
        return String.valueOf(ports.get(0).get("published"));
    }

    // 서버에서 실제로 뜨는 서비스만 본다. profiles가 있는 서비스는 도구용(복구 리허설, 마이그레이션 CLI)이라 서버에 배포하지 않는다.
    private static Map<String, Map<String, Object>> serverServices()
            throws IOException, InterruptedException {
        Map<String, Map<String, Object>> servers =
                new LinkedHashMap<>(services(effectiveProdConfig("")));
        servers.values().removeIf(service -> service.containsKey("profiles"));
        return servers;
    }

    @SuppressWarnings("unchecked")
    private static List<String> securityOptions(Map<String, Object> service) {
        return (List<String>) service.getOrDefault("security_opt", List.of());
    }

    @SuppressWarnings("unchecked")
    private static Set<String> environmentKeys(Map<String, Object> service) {
        return ((Map<String, Object>) service.get("environment")).keySet();
    }

    private static long bytes(Object memLimit) {
        return memLimit == null ? 0 : Long.parseLong(String.valueOf(memLimit));
    }

    // 한도는 복제본마다 따로 적용된다.
    @SuppressWarnings("unchecked")
    private static int replicas(Map<String, Object> service) {
        Map<String, Object> deploy = (Map<String, Object>) service.get("deploy");
        if (deploy == null) {
            return 1;
        }
        return (int) deploy.getOrDefault("replicas", 1);
    }

    private static int cpuShares(Map<String, Object> service) {
        Object value = service.get("cpu_shares");
        return value == null ? 0 : Integer.parseInt(String.valueOf(value));
    }
}
