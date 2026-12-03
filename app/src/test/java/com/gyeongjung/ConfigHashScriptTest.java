package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 서비스가 마운트하는 설정 파일의 내용 해시(ops/config-hash.sh)의 약속을 지킨다(#63).
// 파일 하나를 마운트한 컨테이너는 git이 파일을 바꿔치기해도 옛 내용을 보고, 폴더를 마운트한 Grafana도 시작 때만 읽는다. 그래서
// compose가 파일 내용이 바뀐 것을 알도록 서비스 설정(라벨)에 이 해시를 넣는다. 실제로 다시 만들어지는지는 진짜 compose로 따로 확인한다.
class ConfigHashScriptTest {

    private static final List<String> REQUIRED_SERVICES =
            List.of("prometheus", "grafana", "nginx", "backup", "certbot-renew", "blackbox");

    @Test
    void compose가_ops에서_마운트하는_경로는_모두_해시가_바뀌는_변경을_잡는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Map<String, Set<String>> mounts = ConfigMounts.opsMounts();
        // compose를 못 읽어서 비어 있는 채로 통과하는 일이 없게, 알려진 서비스가 읽혔는지부터 본다.
        assertThat(mounts.keySet()).containsAll(REQUIRED_SERVICES);

        // when
        List<String> missed = new ArrayList<>();
        for (Map.Entry<String, String> mount : servicePaths(mounts)) {
            if (!hashChangesWhenEdited(root, mount.getKey(), mount.getValue())) {
                missed.add(mount.getKey() + " " + mount.getValue());
            }
        }

        // then
        assertThat(missed).as("해시가 바뀌지 않은 (서비스 마운트 경로)").isEmpty();
    }

    @Test
    void 마운트한_폴더에서_파일이_지워져도_해시가_바뀐다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        String before = ConfigMounts.hash(root, "grafana");

        // when
        Files.delete(root.resolve("ops/grafana/alerting/rules.yml"));

        // then
        assertThat(ConfigMounts.hash(root, "grafana")).isNotEqualTo(before);
    }

    @Test
    void 마운트한_폴더의_파일_이름만_바뀌어도_해시가_바뀐다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        String before = ConfigMounts.hash(root, "nginx");

        // when
        // nginx 이미지는 templates의 파일 이름에서 .template을 떼어 conf.d의 설정 파일 이름으로 쓴다. 내용이 같아도 이름이 바뀌면
        // 다른 설정이다.
        Files.move(
                root.resolve("ops/nginx/templates/default.conf.template"),
                root.resolve("ops/nginx/templates/renamed.conf.template"));

        // then
        assertThat(ConfigMounts.hash(root, "nginx")).isNotEqualTo(before);
    }

    @Test
    void 한_서비스의_설정_파일만_바뀌면_그_서비스의_해시만_바뀐다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Map<String, String> before = hashes(root);

        // when
        // prometheus.yml은 blackbox.yml과 같은 폴더에 있지만 서로 다른 서비스가 마운트한다.
        Path file = root.resolve("ops/prometheus/prometheus.yml");
        Files.writeString(file, Files.readString(file) + "\n# 바뀜\n");

        // then
        assertThat(changedServices(before, hashes(root))).containsExactly("prometheus");
    }

    @Test
    void 아무_서비스도_마운트하지_않는_파일이_바뀌어도_해시는_그대로다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Map<String, String> before = hashes(root);

        // when
        Path file = root.resolve("ops/smoke.sh");
        Files.writeString(file, Files.readString(file) + "\n# 바뀜\n");

        // then
        assertThat(changedServices(before, hashes(root))).isEmpty();
    }

    @Test
    void 같은_내용이면_같은_해시를_내고_해시는_64자리_16진수다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));

        // when
        String first = ConfigMounts.hash(root, "nginx");
        String second = ConfigMounts.hash(root, "nginx");

        // then
        assertThat(first).isEqualTo(second).matches("[0-9a-f]{64}");
    }

    @Test
    void 알_수_없는_서비스는_2로_끝난다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));

        // when
        ProcessOutput run = ConfigMounts.runHash(root, "no-such-service");

        // then
        assertThat(run.exitCode()).isEqualTo(2);
    }

    @Test
    void 마운트할_파일이_없으면_해시를_내지_않고_2로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Files.delete(root.resolve("ops/prometheus/prometheus.yml"));

        // when
        ProcessOutput run = ConfigMounts.runHash(root, "prometheus");

        // then
        // 없는 경로를 빼고 해시를 내면 파일이 지워진 배포가 "바뀌지 않음"으로 보이고, compose는 없는 마운트 원본을 폴더로 만들어 버린다.
        assertThat(run.exitCode()).isEqualTo(2);
    }

    @Test
    void 읽을_수_없는_파일이_있으면_불완전한_해시를_내지_않고_2로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Path unreadable = root.resolve("ops/nginx/nginx.conf");
        Files.setPosixFilePermissions(unreadable, Set.<PosixFilePermission>of());
        // 파일 권한을 무시하는 환경(root)에서는 읽을 수 없는 상태를 만들 수 없다.
        assumeFalse(Files.isReadable(unreadable));

        // when
        ProcessOutput single = ConfigMounts.runHash(root, "nginx");
        ProcessOutput all = ConfigMounts.runHash(root, "--env");

        // then
        // 이름순으로 뒤에 읽을 수 있는 파일(templates)이 남아 있어도 중간 파일의 실패를 성공으로 넘기면, 이 파일의 내용만 바뀐
        // 배포가 해시가 같아서 재생성을 놓친다(#67 리뷰).
        assertThat(single.exitCode()).isEqualTo(2);
        assertThat(all.exitCode()).isEqualTo(2);
    }

    @Test
    void env_출력은_서비스마다_CONFIG_HASH_이름과_해시를_한_줄씩_낸다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path root = ConfigMounts.copyOps(temp.resolve("repo"));
        Map<String, String> expected = new TreeMap<>();
        for (String service : ConfigMounts.opsMounts().keySet()) {
            expected.put(ConfigMounts.envName(service), ConfigMounts.hash(root, service));
        }

        // when
        Map<String, String> actual = ConfigMounts.hashEnvironment(root);

        // then
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    @SuppressWarnings("unchecked")
    void 해시가_필요한_서비스는_compose에서_해시_환경변수를_라벨로_단다() throws IOException {
        // given
        Map<String, Object> root =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(
                                Files.readString(
                                        RepositoryFiles.root().resolve("docker-compose.yml")));
        Map<String, Object> services = (Map<String, Object>) root.get("services");

        // when
        Map<String, Object> labelByService = new LinkedHashMap<>();
        for (String service : ConfigMounts.opsMounts().keySet()) {
            Map<String, Object> definition = (Map<String, Object>) services.get(service);
            Map<String, Object> labels =
                    (Map<String, Object>) definition.getOrDefault("labels", Map.of());
            labelByService.put(service, labels.get("gyeongjung.config-hash"));
        }

        // then
        // 라벨 값은 compose가 읽는 환경변수 자리표시다. 기본값을 비워 두어서 배포 스크립트 밖에서 compose를 불러도 오류 없이 돈다.
        Map<String, Object> expected = new LinkedHashMap<>();
        for (String service : ConfigMounts.opsMounts().keySet()) {
            expected.put(service, "${" + ConfigMounts.envName(service) + ":-}");
        }
        assertThat(labelByService).isEqualTo(expected);
    }

    private static List<Map.Entry<String, String>> servicePaths(Map<String, Set<String>> mounts) {
        return mounts.entrySet().stream()
                .flatMap(mount ->
                        mount.getValue().stream().map(path -> Map.entry(mount.getKey(), path)))
                .toList();
    }

    // 마운트 경로의 파일 하나를 바꿔 보고 서비스의 해시가 바뀌는지 본다. 바꾼 파일은 되돌려 놓는다.
    private static boolean hashChangesWhenEdited(Path root, String service, String path)
            throws IOException, InterruptedException {
        Path changed = firstFile(root.resolve(path));
        String original = Files.readString(changed);
        String before = ConfigMounts.hash(root, service);
        Files.writeString(changed, original + "\n# 바뀜\n");
        String after = ConfigMounts.hash(root, service);
        Files.writeString(changed, original);
        return !before.equals(after);
    }

    private static Map<String, String> hashes(Path root) throws IOException, InterruptedException {
        Map<String, String> hashes = new TreeMap<>();
        for (String service : ConfigMounts.opsMounts().keySet()) {
            hashes.put(service, ConfigMounts.hash(root, service));
        }
        return hashes;
    }

    private static Set<String> changedServices(
            Map<String, String> before, Map<String, String> after) {
        Set<String> changed = new TreeSet<>();
        before.forEach((service, hash) -> {
            if (!hash.equals(after.get(service))) {
                changed.add(service);
            }
        });
        return changed;
    }

    // 파일이면 그 파일, 폴더이면 그 안의 첫 파일(이름순)
    private static Path firstFile(Path path) throws IOException {
        if (Files.isRegularFile(path)) {
            return path;
        }
        try (Stream<Path> files = Files.walk(path)) {
            return files.filter(Files::isRegularFile)
                    .sorted()
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("마운트한 폴더가 비어 있다: " + path));
        }
    }
}
