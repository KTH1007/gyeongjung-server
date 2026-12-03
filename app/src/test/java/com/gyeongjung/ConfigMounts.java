package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// 서비스가 ops/ 아래에서 마운트하는 설정 파일과 그 해시 스크립트(ops/config-hash.sh)를 다루는 시험 도우미다(#63).
final class ConfigMounts {

    // 요청 때마다 새로 만들어 실행하고 끝나는 서비스는 마운트한 파일이 낡을 일이 없어 해시를 달지 않는다.
    static final Set<String> RUN_ONCE = Set.of("certbot");

    // !reset 같은 사용자 정의 태그가 있는 prod 오버레이는 SafeConstructor가 읽지 못하고, 거기에는 ops 마운트가 없다.
    private static final List<String> COMPOSE_FILES =
            List.of("docker-compose.yml", "docker-compose.alerting.yml");

    private ConfigMounts() {}

    // 서비스 이름 -> 그 서비스가 마운트하는 ops 경로(저장소 루트 기준, 파일이나 폴더)
    static Map<String, Set<String>> opsMounts() throws IOException {
        Map<String, Set<String>> mounts = new LinkedHashMap<>();
        for (String file : COMPOSE_FILES) {
            collectOpsMounts(file, mounts);
        }
        return mounts;
    }

    @SuppressWarnings("unchecked")
    private static void collectOpsMounts(String file, Map<String, Set<String>> mounts)
            throws IOException {
        Map<String, Object> root =
                new Yaml(new SafeConstructor(new LoaderOptions()))
                        .load(Files.readString(RepositoryFiles.root().resolve(file)));
        Map<String, Object> services = (Map<String, Object>) root.get("services");
        services.forEach((name, definition) -> {
            if (RUN_ONCE.contains(name)) {
                return;
            }
            Object volumes = ((Map<String, Object>) definition).get("volumes");
            if (!(volumes instanceof List<?> entries)) {
                return;
            }
            for (Object entry : entries) {
                if (entry instanceof String volume && volume.startsWith("./ops/")) {
                    mounts.computeIfAbsent(name, key -> new LinkedHashSet<>())
                            .add(volume.substring(2, volume.indexOf(':')));
                }
            }
        });
    }

    static String envName(String service) {
        // 터키어 같은 로캘에서는 i가 İ가 되어 스크립트가 내는 이름과 달라진다.
        return "CONFIG_HASH_" + service.toUpperCase(Locale.ROOT).replace('-', '_');
    }

    // 저장소의 ops/를 destination/ops로 복사해서 destination을 저장소 루트처럼 쓴다. 권한 비트도 그대로 가져간다.
    static Path copyOps(Path destination) throws IOException {
        Path source = RepositoryFiles.root().resolve("ops");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path from : (Iterable<Path>) files::iterator) {
                Path to = destination.resolve("ops").resolve(source.relativize(from).toString());
                if (Files.isDirectory(from)) {
                    Files.createDirectories(to);
                } else {
                    Files.createDirectories(to.getParent());
                    Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
        return destination;
    }

    static ProcessOutput runHash(Path root, String... args)
            throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>(List.of("bash", "ops/config-hash.sh"));
        command.addAll(List.of(args));
        ProcessBuilder builder =
                new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).as("config-hash.sh가 30초 안에 끝나야 한다").isTrue();
        return run;
    }

    static String hash(Path root, String service) throws IOException, InterruptedException {
        ProcessOutput run = runHash(root, service);
        assertThat(run.exitCode()).as("config-hash.sh %s: %s", service, run.output()).isZero();
        return run.output().trim();
    }

    // "--env"가 내는 CONFIG_HASH_<서비스>=<해시> 줄들
    static Map<String, String> hashEnvironment(Path root) throws IOException, InterruptedException {
        ProcessOutput run = runHash(root, "--env");
        assertThat(run.exitCode()).as("config-hash.sh --env: %s", run.output()).isZero();
        Map<String, String> environment = new TreeMap<>();
        for (String line : run.output().strip().split("\n")) {
            int equals = line.indexOf('=');
            assertThat(equals).as("이름=값 형식이어야 한다: '%s'", line).isPositive();
            environment.put(line.substring(0, equals), line.substring(equals + 1));
        }
        return environment;
    }
}
