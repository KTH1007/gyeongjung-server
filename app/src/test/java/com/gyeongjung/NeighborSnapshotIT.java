package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 배포 전후 이웃 컨테이너 비교(#94)가 쓰는 목록을 진짜 docker로 만든다. 가짜 docker로는 docker inspect에 넘기는 형식이
// 실제로 시작 시각과 포트를 내는지 알 수 없다. 함수는 ops/release.sh에서 그대로 떼어 와서 돌린다.
class NeighborSnapshotIT {

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final List<String> names = new ArrayList<>();

    @TempDir Path temp;

    @AfterEach
    void 띄운_컨테이너를_지운다() throws IOException, InterruptedException {
        for (String name : names) {
            docker("rm", "-f", name);
        }
    }

    @Test
    void 우리_프로젝트가_아닌_컨테이너만_시작_시각과_포트까지_담는다() throws IOException, InterruptedException {
        // given
        String ours = start("ours", "--label", "com.docker.compose.project=gyeongjung");
        String neighbor =
                start(
                        "neighbor",
                        "--label",
                        "com.docker.compose.project=neighbor-" + suffix,
                        "-p",
                        "127.0.0.1::80");
        String plain = start("plain");

        // when
        List<String> before = snapshot();
        // 요청은 빈 호스트 포트(127.0.0.1::80)라서 실제로 받은 포트는 따로 적어야 사람이 찾아갈 수 있다. 다시 시작하면 바뀌므로 지금 읽는다
        String hostPort = docker("port", name("neighbor"), "80/tcp").strip().replaceAll(".*:", "");
        docker("restart", name("ours"));
        List<String> oursRestarted = snapshot();
        docker("restart", name("neighbor"));
        List<String> neighborRestarted = snapshot();
        docker("stop", name("plain"));
        List<String> plainStopped = snapshot();

        // then
        assertThat(before).noneMatch(line -> line.contains(ours));
        assertThat(line(before, neighbor))
                .startsWith("neighbor-" + suffix)
                .contains("running", "80/tcp", "\"HostPort\":\"" + hostPort + "\"");
        assertThat(line(before, plain)).startsWith("- ");
        assertThat(line(oursRestarted, neighbor)).as("우리만 다시 시작").isEqualTo(line(before, neighbor));
        assertThat(line(neighborRestarted, neighbor))
                .as("이웃 다시 시작")
                .isNotEqualTo(line(before, neighbor));
        assertThat(line(plainStopped, plain)).contains("exited");
    }

    private String start(String role, String... options) throws IOException, InterruptedException {
        names.add(name(role));
        List<String> command = new ArrayList<>(List.of("run", "-d", "--name", name(role)));
        command.addAll(List.of(options));
        command.add(nginxImage());
        return docker(command.toArray(String[]::new)).strip();
    }

    private String name(String role) {
        return "neighbor-it-" + role + "-" + suffix;
    }

    private static String line(List<String> snapshot, String id) {
        return snapshot.stream().filter(line -> line.contains(id)).findFirst().orElseThrow();
    }

    // ops/release.sh의 neighbor_snapshot 함수만 떼어 실행한다.
    private List<String> snapshot() throws IOException, InterruptedException {
        String release = Files.readString(RepositoryFiles.root().resolve("ops/release.sh"));
        Matcher function =
                Pattern.compile("(?ms)^neighbor_snapshot\\(\\) \\{.*?^\\}$").matcher(release);
        assertThat(function.find()).as("ops/release.sh의 neighbor_snapshot 함수").isTrue();
        Path script = temp.resolve("snapshot.sh");
        Files.writeString(script, function.group() + "\nneighbor_snapshot\n");
        ProcessOutput run = ProcessOutput.run(new ProcessBuilder("bash", script.toString()), 60);
        assertThat(run.exitCode()).as(run.output()).isZero();
        return run.output().lines().toList();
    }

    // compose의 nginx 이미지를 쓴다. 다른 시험이 이미 받아 두므로 새로 받을 일이 적다.
    private static String nginxImage() throws IOException {
        String compose = Files.readString(RepositoryFiles.root().resolve("docker-compose.yml"));
        Matcher image = Pattern.compile("image: (nginx:\\S+)").matcher(compose);
        assertThat(image.find()).isTrue();
        return image.group(1);
    }

    private static String docker(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        ProcessOutput run =
                ProcessOutput.run(new ProcessBuilder(command).redirectErrorStream(true), 120);
        assertThat(run.exitCode()).as("docker %s: %s", List.of(args), run.output()).isZero();
        return run.output();
    }
}
