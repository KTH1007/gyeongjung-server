package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 우리 컨테이너의 메모리 한도 합을 예산 안에 두고 docs/deploy.md의 숫자와 어긋나지 않게 한다(#40).
// 같은 서버에서 이웃 서비스가 메모리를 나눠 쓰므로, 한도 없는 서비스나 분류 없이 늘어나는 한도를 CI에서 막는다.
class ComposeMemoryBudgetTest {

    // 서버가 떠 있는 동안 계속 도는 서비스(서버의 prod 오버레이가 profiles를 비워 항상 켠다).
    private static final Set<String> ALWAYS_ON =
            Set.of(
                    "mysql",
                    "worker",
                    "api",
                    "prometheus",
                    "grafana",
                    "nginx",
                    "backup",
                    "node-exporter",
                    "certbot-renew",
                    "blackbox",
                    "slowlog-rotate");
    // 필요할 때만 한 번 돌고 끝나는 서비스(첫 인증서 발급, 복구 리허설과 그 안의 Flyway CLI). 합계에 넣지 않고 문서에 따로 적는다.
    private static final Set<String> ON_DEMAND = Set.of("certbot", "drill-mysql", "flyway");
    // 우리 컨테이너 한도 합의 예산 상한(서버 24GB의 25%, 설계 3.43). 이웃 서비스까지 합친 80% 기준은 docs/deploy.md에서 서버 값으로 계산한다.
    private static final long OUR_BUDGET_MIB = 6 * 1024;

    @Test
    void 모든_서비스는_메모리_한도가_있고_항상_도는_것이나_필요할_때만_도는_것으로_분류되어_있다() throws IOException {
        // given
        Map<String, Long> limits = memoryLimitsMiB();
        Set<String> services = limits.keySet();

        // when & then
        // 한도 없는 서비스는 서버 메모리를 다 먹을 수 있어 이웃 서비스에 닿는다(설계 3.43의 대안 ②).
        assertThat(servicesWithoutLimit()).as("mem_limit이 없는 서비스").isEmpty();
        // 새 서비스는 분류를 정해야 한다. 항상 도는 것이면 아래 합계에 들어가 예산을 검사받는다.
        assertThat(services)
                .as("분류되지 않은 서비스는 ALWAYS_ON이나 ON_DEMAND에 넣는다")
                .allMatch(name -> ALWAYS_ON.contains(name) || ON_DEMAND.contains(name));
        assertThat(services).containsAll(ALWAYS_ON).containsAll(ON_DEMAND);
    }

    @Test
    void 항상_도는_서비스의_메모리_한도_합은_우리_예산_6GiB_이내다() throws IOException {
        // when
        long total = alwaysOnTotalMiB();

        // then
        assertThat(total).isLessThanOrEqualTo(OUR_BUDGET_MIB);
    }

    @Test
    void 문서의_한도_합은_compose에서_계산한_값과_같다() throws IOException {
        // given
        String deploy = Files.readString(RepositoryFiles.root().resolve("docs/deploy.md"));

        // when
        String expected = String.format("%,dMiB", alwaysOnTotalMiB());

        // then
        // 한도를 바꾸면 이 시험이 실패해서 문서의 계산(이웃 서비스까지 합친 80% 기준)을 다시 하게 한다.
        assertThat(deploy).as("docs/deploy.md에 우리 한도 합 %s", expected).contains(expected);
    }

    private static long alwaysOnTotalMiB() throws IOException {
        Map<String, Long> limits = memoryLimitsMiB();
        Map<String, Object> services = services();
        return ALWAYS_ON.stream()
                .mapToLong(name -> limits.get(name) * replicas(services.get(name)))
                .sum();
    }

    // 한도는 복제본마다 따로 적용되므로, 2개를 띄우면 서버에서는 한도의 2배까지 쓴다.
    @SuppressWarnings("unchecked")
    private static int replicas(Object service) {
        Object deploy = ((Map<String, Object>) service).get("deploy");
        if (deploy == null) {
            return 1;
        }
        return (int) ((Map<String, Object>) deploy).getOrDefault("replicas", 1);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> services() throws IOException {
        Map<String, Object> root =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root().resolve("docker-compose.yml")));
        return (Map<String, Object>) root.get("services");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> memoryLimitsMiB() throws IOException {
        Map<String, Long> limits = new TreeMap<>();
        services()
                .forEach((name, definition) -> {
                    Object limit = ((Map<String, Object>) definition).get("mem_limit");
                    if (limit != null) {
                        limits.put(name, toMiB(String.valueOf(limit)));
                    }
                });
        return limits;
    }

    @SuppressWarnings("unchecked")
    private static Set<String> servicesWithoutLimit() throws IOException {
        Set<String> without = new java.util.TreeSet<>();
        services()
                .forEach((name, definition) -> {
                    if (((Map<String, Object>) definition).get("mem_limit") == null) {
                        without.add(name);
                    }
                });
        return without;
    }

    // compose의 mem_limit 표기(64m, 1g)를 MiB로 바꾼다. 읽지 못하는 표기는 조용히 넘기지 않고 실패시킨다.
    private static long toMiB(String value) {
        String text = value.trim().toLowerCase();
        long number = Long.parseLong(text.substring(0, text.length() - 1));
        return switch (text.charAt(text.length() - 1)) {
            case 'm' -> number;
            case 'g' -> number * 1024;
            default -> throw new IllegalArgumentException("지원하지 않는 mem_limit 표기: " + value);
        };
    }
}
