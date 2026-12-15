package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 서버 저장소의 파일을 배포할 커밋으로 맞춘 뒤 배포하는 스크립트(ops/release.sh, ops/sync-repo.sh)의 약속을 지킨다(#61).
// 진짜 git 저장소 둘(GitHub 자리의 원본, 서버 자리의 clone)을 쓰고 deploy.sh와 docker만 가짜로 바꿔 끼운다.
class ReleaseScriptTest {

    // 어느 커밋의 스크립트가 어떤 파일 상태에서 불렸는지 남긴다. state/exit가 있으면 그 종료 코드로 끝난다.
    private static final String FAKE_DEPLOY =
            """
            #!/bin/bash
            # version: %s
            echo "deploy $1 script=%s config=$(cat config.txt) previous=${PREVIOUS_COMMIT:-}" >> "$FAKE_STATE/calls.log"
            if [ -f "$FAKE_STATE/containers_after" ]; then cp "$FAKE_STATE/containers_after" "$FAKE_STATE/containers"; fi
            rm -f "$FAKE_STATE/ps_fail_before"
            exit "$(cat "$FAKE_STATE/exit" 2> /dev/null || echo 0)"
            """;

    // 서버의 사전 점검 자리. 불린 태그와 커밋을 남기고 state/preflight_exit의 종료 코드로 끝난다.
    private static final String FAKE_PREFLIGHT =
            """
            #!/bin/bash
            echo "preflight $1 script=%s" >> "$FAKE_STATE/preflight.log"
            exit "$(cat "$FAKE_STATE/preflight_exit" 2> /dev/null || echo 0)"
            """;

    // 지금 도는 worker의 이미지 태그를 state/running에서 읽는다.
    private static final String FAKE_DOCKER =
            """
            #!/bin/bash
            running=$(cat "$FAKE_STATE/running" 2> /dev/null)
            case "$1" in
              compose) [ -n "$running" ] && echo worker-cid ;;
              ps)
                if [ -f "$FAKE_STATE/ps_fail" ] || [ -f "$FAKE_STATE/ps_fail_before" ]; then
                  echo "Error: No such object: bbb111" >&2
                  exit 1
                fi
                cut -d' ' -f2 "$FAKE_STATE/containers" 2> /dev/null
                ;;
              inspect)
                if [ "$3" != "{{.Config.Image}}" ] && [ -f "$FAKE_STATE/inspect_fail" ]; then
                  echo "Error: No such object: bbb111" >&2
                  exit 1
                fi
                if [ "$3" = "{{.Config.Image}}" ]; then
                  echo "ghcr.io/example/gyeongjung-server:$running"
                else
                  cat "$FAKE_STATE/containers" 2> /dev/null
                fi
                ;;
            esac
            exit 0
            """;

    @TempDir Path temp;

    private Path origin;
    private Path server;
    private String first;

    @BeforeEach
    void 원본_저장소와_서버의_clone을_만든다() throws IOException, InterruptedException {
        origin = Files.createDirectories(temp.resolve("origin"));
        server = temp.resolve("server");
        Files.createDirectories(temp.resolve("state"));
        Files.createFile(temp.resolve("state/calls.log"));
        Files.createFile(temp.resolve("state/preflight.log"));
        executable(Files.createDirectories(temp.resolve("bin")).resolve("docker"), FAKE_DOCKER);

        git(origin, "init", "-q", "-b", "main");
        Files.createDirectories(origin.resolve("ops"));
        for (String script : List.of("release.sh", "sync-repo.sh")) {
            Path source = RepositoryFiles.root().resolve("ops").resolve(script);
            Files.copy(
                    source,
                    origin.resolve("ops").resolve(script),
                    StandardCopyOption.COPY_ATTRIBUTES);
        }
        Files.writeString(origin.resolve(".gitignore"), ".env\n");
        first = commitVersion("v1");
        git(temp, "clone", "-q", origin.toString(), server.toString());
        Files.writeString(server.resolve(".env"), "DB_PASSWORD=secret\n");
        running(first);
    }

    @Test
    void 배포할_커밋으로_파일을_맞춘_뒤_그_커밋의_배포_스크립트를_돌린다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(calls())
                .containsExactly("deploy " + second + " script=v2 config=v2 previous=" + first);
        assertThat(head()).isEqualTo(second);
        assertThat(Files.readString(server.resolve(".env"))).isEqualTo("DB_PASSWORD=secret\n");
        assertThat(preflights()).as("수동 배포의 사전 점검은 러너가 먼저 한다").isEmpty();
    }

    @Test
    void 배포할_커밋보다_뒤의_커밋은_가져오지_않는다() throws IOException, InterruptedException {
        // given: 이미지를 만드는 동안 다른 변경이 머지됐다. 이미지와 설정이 다른 커밋이면 안 된다
        String second = commitVersion("v2");
        commitVersion("v3");

        // when
        ProcessOutput result = release("auto", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(calls()).singleElement().asString().contains("script=v2 config=v2");
        assertThat(head()).isEqualTo(second);
    }

    @Test
    void main에_없는_커밋은_배포하지_않고_파일도_바꾸지_않는다() throws IOException, InterruptedException {
        // given: 머지되지 않은 브랜치의 커밋이 서버에 있다
        git(origin, "switch", "-q", "-c", "feature");
        String unmerged = commitVersion("evil");
        git(origin, "switch", "-q", "main");
        git(server, "fetch", "-q", "origin", "feature");

        // when
        ProcessOutput result = release("deploy", unmerged);
        ProcessOutput unknown = release("deploy", "deadbeefdeadbeef");

        // then
        assertThat(result.exitCode()).isEqualTo(10);
        assertThat(unknown.exitCode()).isEqualTo(10);
        assertThat(calls()).isEmpty();
        assertThat(head()).isEqualTo(first);
    }

    @Test
    void 서버에서_고친_파일이_있으면_덮어쓰지_않고_멈춘다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        Files.writeString(server.resolve("config.txt"), "손으로 고침");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).isEqualTo(10);
        assertThat(result.output()).contains("config.txt");
        assertThat(calls()).isEmpty();
        assertThat(Files.readString(server.resolve("config.txt"))).isEqualTo("손으로 고침");
    }

    @Test
    void 서버에서_고친_파일이_이번_배포와_상관없는_파일이어도_멈춘다() throws IOException, InterruptedException {
        // given: 두 커밋 사이에 바뀌지 않는 파일은 git이 고친 내용을 그대로 둔 채 넘어가서, 손으로 고친 설정으로 배포된다
        String second = commitVersion("v2");
        Files.writeString(server.resolve(".gitignore"), ".env\n손으로 고침\n");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).isEqualTo(10);
        assertThat(result.output()).contains(".gitignore");
        assertThat(calls()).isEmpty();
        assertThat(head()).isEqualTo(first);
    }

    @Test
    void 파일을_바꾸다_실패하면_원래_커밋으로_되돌리고_10으로_끝난다() throws IOException, InterruptedException {
        // given: checkout이 파일 일부를 바꾼 뒤 실패한 상황(디스크 부족 등)
        String second = commitVersion("v2");
        failingGit("checkout");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isEqualTo(10);
        assertThat(calls()).isEmpty();
        assertThat(head()).isEqualTo(first);
        assertThat(Files.readString(server.resolve("config.txt"))).isEqualTo("v1");
        assertThat(git(server, "status", "--porcelain")).isEmpty();
    }

    @Test
    void 파일을_바꾸다_실패하고_되돌리지도_못하면_사람이_봐야_하므로_30으로_끝난다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        failingGit("checkout|reset");

        // when
        ProcessOutput result = release("deploy", second);

        // then: 10은 "서버는 바뀌지 않았다"는 뜻이라 쓰면 안 된다
        assertThat(result.exitCode()).as(result.output()).isEqualTo(30);
        assertThat(result.output()).contains("일부만 바뀌었을 수 있다");
        assertThat(calls()).isEmpty();
    }

    @Test
    void 배포_전_단계에서_멈추면_파일도_원래_커밋으로_되돌린다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        deployExits(10);

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).isEqualTo(10);
        assertThat(head()).isEqualTo(first);
        assertThat(Files.readString(server.resolve("config.txt"))).isEqualTo("v1");
    }

    @Test
    void 배포의_종료_코드를_그대로_돌려준다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        deployExits(30);

        // when & then
        assertThat(release("deploy", second).exitCode()).isEqualTo(30);
    }

    @Test
    void 자동_배포는_문서와_시험만_바뀌었으면_배포하지_않고_4로_끝난다() throws IOException, InterruptedException {
        // given
        commitFile("docs/runbook.md", "문서");
        commitFile("README.md", "문서");
        commitFile("app/src/test/java/ATest.java", "시험");
        commitFile("shared/src/testFixtures/java/Fixture.java", "시험");
        String last = commitFile(".github/workflows/ci.yml", "워크플로");
        preflightExits(12);

        // when
        ProcessOutput result = release("auto", last);

        // then
        assertThat(result.exitCode()).as(result.output()).isEqualTo(4);
        assertThat(calls()).isEmpty();
        assertThat(head()).as("서버의 문서도 최신이 된다").isEqualTo(last);
        assertThat(preflights()).as("배포하지 않으면 사전 점검도 하지 않는다").isEmpty();
    }

    @Test
    void 자동_배포는_배포하기로_정한_뒤_새_커밋의_사전_점검을_하고_막히면_파일을_되돌리고_12로_끝난다()
            throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        preflightExits(12);

        // when
        ProcessOutput result = release("auto", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isEqualTo(12);
        assertThat(preflights()).containsExactly("preflight " + second + " script=v2");
        assertThat(calls()).isEmpty();
        assertThat(head()).isEqualTo(first);
    }

    @Test
    void 자동_배포는_모르는_파일이_하나라도_섞이면_배포한다() throws IOException, InterruptedException {
        // given
        List<String> paths =
                List.of(
                        "app/src/main/java/A.java",
                        "app/src/main/resources/db/migration/V2__x.sql",
                        "docker-compose.yml",
                        "ops/nginx/nginx.conf",
                        "Dockerfile",
                        "새_파일");
        List<String> skipped = new ArrayList<>();

        // when
        for (String path : paths) {
            commitFile("docs/" + paths.indexOf(path) + ".md", "문서");
            String commit = commitFile(path, "바뀜");
            if (release("auto", commit).exitCode() != 0) {
                skipped.add(path);
            }
            running(commit);
        }

        // then
        assertThat(skipped).as("배포했어야 하는데 건너뛴 변경").isEmpty();
        assertThat(calls()).hasSize(paths.size());
    }

    @Test
    void 자동_배포는_변경_목록을_읽지_못하면_건너뛰지_않고_배포한다() throws IOException, InterruptedException {
        // given: 문서만 바뀌었지만 비교가 실패한다. "바뀐 것이 없음"으로 읽으면 배포가 조용히 빠진다
        String last = commitFile("docs/runbook.md", "문서");
        String realGit = which("git");
        executable(
                temp.resolve("bin/git"),
                "#!/bin/bash\n[ \"$1\" = diff ] && exit 128\nexec " + realGit + " \"$@\"\n");

        // when
        ProcessOutput result = release("auto", last);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(calls()).hasSize(1);
    }

    @Test
    void 자동_배포는_서버_파일이_아니라_지금_도는_버전과_비교한다() throws IOException, InterruptedException {
        // given: 관리자가 저장소만 먼저 갱신해서 파일은 최신이지만 도는 버전은 옛것이다
        String second = commitVersion("v2");
        git(server, "pull", "-q");

        // when
        ProcessOutput result = release("auto", second);

        // then: 파일만 보고 "바뀐 것이 없다"고 넘어가면 새 버전이 영영 안 나간다. 실패하면 되돌릴 곳도 도는 버전이다
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(calls()).singleElement().asString().endsWith("previous=" + first);
    }

    @Test
    void 자동_배포는_지금_도는_버전보다_옛_커밋이나_같은_커밋이면_배포하지_않는다() throws IOException, InterruptedException {
        // given: CI가 늦게 끝난 옛 커밋이 새 버전 뒤에 도착한다
        String second = commitVersion("v2");
        git(server, "pull", "-q");
        running(second);

        // when
        ProcessOutput older = release("auto", first);
        ProcessOutput same = release("auto", second);

        // then
        assertThat(older.exitCode()).as(older.output()).isEqualTo(4);
        assertThat(same.exitCode()).as(same.output()).isEqualTo(4);
        assertThat(calls()).isEmpty();
        assertThat(head()).isEqualTo(second);
    }

    @Test
    void 수동_배포는_옛_커밋으로_되돌리면_설정도_그_커밋으로_되돌린다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        git(server, "pull", "-q");
        running(second);

        // when
        ProcessOutput result = release("deploy", first);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(calls())
                .containsExactly("deploy " + first + " script=v1 config=v1 previous=" + second);
        assertThat(head()).isEqualTo(first);
    }

    @Test
    void GitHub에_닿지_못해도_서버가_이미_아는_커밋으로는_되돌릴_수_있다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        git(server, "pull", "-q");
        running(second);
        git(server, "remote", "set-url", "origin", temp.resolve("gone").toString());

        // when & then
        assertThat(release("deploy", first).exitCode()).isZero();
        assertThat(head()).isEqualTo(first);
    }

    @Test
    void 파일_맞추기를_모르는_옛_커밋은_설정을_그대로_두고_이미지만_배포한다() throws IOException, InterruptedException {
        // given: 그 커밋으로 파일까지 되돌리면 서버의 배포 스크립트가 이 기능이 없던 때로 돌아가 다음 자동 배포가 막힌다
        git(origin, "rm", "-q", "ops/sync-repo.sh");
        String old = commitVersion("old");
        git(origin, "checkout", "-q", first, "--", "ops/sync-repo.sh");
        String latest = commitVersion("v3");
        git(server, "pull", "-q");
        running(latest);

        // when
        Files.writeString(server.resolve(".gitignore"), ".env\n손으로 고침\n");
        ProcessOutput dirty = release("deploy", old);
        git(server, "checkout", "-q", "--", ".gitignore");
        ProcessOutput result = release("deploy", old);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(dirty.exitCode()).as("옛 커밋이어도 손으로 고친 파일이 있으면 멈춘다").isEqualTo(10);
        assertThat(calls()).singleElement().asString().contains("deploy " + old, "config=v3");
        assertThat(head()).isEqualTo(latest);
    }

    @Test
    void 도는_버전이_없는_첫_배포도_한다() throws IOException, InterruptedException {
        // given
        Files.delete(temp.resolve("state/running"));

        // when & then
        assertThat(release("auto", first).exitCode()).isZero();
        assertThat(calls()).hasSize(1);
    }

    @Test
    void 갱신한_파일은_컨테이너의_다른_사용자도_읽을_수_있다() throws IOException, InterruptedException {
        // given: 강제 명령(ssh-deploy.sh)은 umask 077로 돈다. 그대로 만들면 prometheus와 grafana가 설정 파일을 못 읽는다
        String second = commitVersion("v2");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(Files.getPosixFilePermissions(server.resolve("config.txt")))
                .contains(PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ);
        assertThat(Files.getPosixFilePermissions(server.resolve("ops/deploy.sh")))
                .contains(PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE);
    }

    // docker inspect가 내는 줄: 프로젝트 라벨(없으면 -), ID, 상태, 시작 시각, 재시작 횟수, 공개 포트
    private static final String OURS = "gyeongjung aaa111 running 2026-12-15T01:00:00Z 0 {}";
    private static final String OURS_RECREATED =
            "gyeongjung aaa222 running 2026-12-15T02:00:00Z 0 {}";
    private static final String NEIGHBOR =
            "mogakjak bbb111 running 2026-12-01T00:00:00Z 0 {\"8080/tcp\":[{\"HostPort\":\"8080\"}]}";
    private static final String PLAIN = "- ccc111 exited 2026-11-01T00:00:00Z 0 {}";

    @Test
    void 배포가_우리_컨테이너만_바꿨으면_이웃_비교를_통과한다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        containers(List.of(OURS, NEIGHBOR, PLAIN), List.of(OURS_RECREATED, NEIGHBOR, PLAIN));

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("이웃 컨테이너 2개가 배포 전과 같다");
    }

    @Test
    void 이웃_컨테이너가_다시_시작되거나_다시_만들어지거나_멈추거나_포트가_바뀌면_13으로_알린다()
            throws IOException, InterruptedException {
        // given
        List<String> changes =
                List.of(
                        NEIGHBOR.replace("2026-12-01T00:00:00Z 0", "2026-12-15T02:00:00Z 1"),
                        NEIGHBOR.replace("bbb111", "bbb999"),
                        NEIGHBOR.replace("running", "exited"),
                        NEIGHBOR.replace("\"HostPort\":\"8080\"", "\"HostPort\":\"9090\""));
        List<String> missed = new ArrayList<>();

        // when
        for (String changed : changes) {
            String commit = commitVersion("v" + changes.indexOf(changed));
            containers(List.of(OURS, NEIGHBOR, PLAIN), List.of(OURS_RECREATED, changed, PLAIN));
            ProcessOutput result = release("deploy", commit);
            if (result.exitCode() != 13 || !result.output().contains("이웃 컨테이너가 배포 전과 다르다")) {
                missed.add(changed + " -> " + result.exitCode());
            }
            running(commit);
        }
        containers(List.of(OURS, NEIGHBOR), List.of(OURS));
        ProcessOutput removed = release("deploy", commitVersion("removed"));

        // then: 우리를 되돌려도 이웃이 낫지 않으므로 롤백하지 않고 알린다
        assertThat(missed).as("놓친 변화").isEmpty();
        assertThat(removed.exitCode()).as("이웃 컨테이너가 사라짐").isEqualTo(13);
        assertThat(calls()).hasSize(changes.size() + 1);
    }

    @Test
    void 바뀌거나_사라진_이웃과_새로_생긴_컨테이너의_개수를_로그에_쓴다() throws IOException, InterruptedException {
        // given: 배포 전 이웃 3개 중 1개가 다시 시작됐다. 다음 배포에서는 1개가 다시 만들어지고(새 ID) 1개가 새로 생겼다
        String third = "- ddd111 running 2026-11-02T00:00:00Z 0 {}";
        String restarted = NEIGHBOR.replace("2026-12-01T00:00:00Z", "2026-12-15T02:00:00Z");
        containers(
                List.of(OURS, NEIGHBOR, PLAIN, third),
                List.of(OURS_RECREATED, restarted, PLAIN, third));

        // when
        String v2 = commitVersion("v2");
        ProcessOutput first = release("deploy", v2);
        running(v2);
        containers(
                List.of(OURS, NEIGHBOR, PLAIN),
                List.of(
                        OURS,
                        NEIGHBOR.replace("bbb111", "bbb999"),
                        PLAIN,
                        "- eee111 running 2026-12-15T02:00:00Z 0 {}"));
        ProcessOutput second = release("deploy", commitVersion("v3"));

        // then
        assertThat(first.output()).contains("배포 전 3개 중 1개가 바뀌거나 사라짐, 새 컨테이너 0개");
        assertThat(second.output()).contains("배포 전 2개 중 1개가 바뀌거나 사라짐, 새 컨테이너 2개");
    }

    @Test
    void 이웃의_이름이나_포트는_공개되는_배포_로그에_쓰지_않고_서버에만_남긴다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        String changed = NEIGHBOR.replace("\"HostPort\":\"8080\"", "\"HostPort\":\"9090\"");
        containers(List.of(OURS, NEIGHBOR), List.of(OURS, changed));

        // when: 호출한 쪽의 umask가 느슨해도 이웃 정보 파일은 소유자만 읽어야 한다
        ProcessOutput result = release("deploy", second, "022");

        // then
        assertThat(result.output()).doesNotContain("mogakjak", "bbb111", "8080", "9090");
        try (var files = Files.list(temp.resolve("home/.gyeongjung"))) {
            Path detail =
                    files.filter(f -> f.getFileName().toString().startsWith("neighbors-"))
                            .findFirst()
                            .orElseThrow();
            assertThat(Files.readString(detail)).contains("8080", "9090");
            assertThat(Files.getPosixFilePermissions(detail))
                    .doesNotContain(
                            PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ);
        }
    }

    @Test
    void 롤백된_배포는_이웃이_바뀌어도_롤백의_종료_코드를_지킨다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        containers(List.of(OURS, NEIGHBOR), List.of(OURS, NEIGHBOR.replace("bbb111", "bbb999")));
        deployExits(20);

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).isEqualTo(20);
        assertThat(result.output()).contains("이웃 컨테이너가 배포 전과 다르다");
    }

    @Test
    void 컨테이너_목록을_읽지_못하면_비교는_건너뛰고_배포는_한다() throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        Files.createFile(temp.resolve("state/ps_fail"));

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("이웃 컨테이너 비교를 건너뛴다");
        assertThat(result.output()).as("docker 오류에 담긴 이웃 ID").doesNotContain("bbb111");
        assertThat(calls()).hasSize(1);
    }

    @Test
    void 목록을_받은_직후_이웃이_지워져_inspect가_실패해도_이웃_ID를_로그에_쓰지_않는다()
            throws IOException, InterruptedException {
        // given
        String second = commitVersion("v2");
        containers(List.of(OURS, NEIGHBOR), List.of(OURS, NEIGHBOR));
        Files.createFile(temp.resolve("state/inspect_fail"));

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("이웃 컨테이너 비교를 건너뛴다").doesNotContain("bbb111");
    }

    @Test
    void 차이를_서버에_저장하지_못하면_13은_지키고_저장하지_못했다고_알린다() throws IOException, InterruptedException {
        // given: 홈의 기록 폴더 자리에 파일이 있어서 폴더를 만들 수 없다
        String second = commitVersion("v2");
        containers(List.of(OURS, NEIGHBOR), List.of(OURS, NEIGHBOR.replace("bbb111", "bbb999")));
        Files.createDirectories(temp.resolve("home"));
        Files.writeString(temp.resolve("home/.gyeongjung"), "");

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).isEqualTo(13);
        assertThat(result.output()).contains("차이를 서버에 저장하지 못했다").doesNotContain("에서 본다");
    }

    @Test
    void 배포_전_목록을_읽지_못했으면_배포_뒤_목록과_비교하지_않는다() throws IOException, InterruptedException {
        // given: 비교하면 빈 목록과 비교해서 이웃이 모두 새로 생긴 것으로 잘못 알린다
        String second = commitVersion("v2");
        containers(List.of(OURS, NEIGHBOR), List.of(OURS, NEIGHBOR));
        Files.createFile(temp.resolve("state/ps_fail_before"));

        // when
        ProcessOutput result = release("deploy", second);

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).doesNotContain("이웃 컨테이너가 배포 전과 다르다");
    }

    @Test
    void 입력이_올바르지_않으면_2로_끝난다() throws IOException, InterruptedException {
        // when & then
        assertThat(release("deploy", "latest").exitCode()).isEqualTo(2);
        assertThat(release("remove", first).exitCode()).isEqualTo(2);
        assertThat(calls()).isEmpty();
    }

    private ProcessOutput release(String mode, String tag)
            throws IOException, InterruptedException {
        return release(mode, tag, "077");
    }

    private ProcessOutput release(String mode, String tag, String umask)
            throws IOException, InterruptedException {
        ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                "-c",
                                "umask " + umask + "; exec \"$@\"",
                                "-",
                                server.resolve("ops/release.sh").toString(),
                                mode,
                                tag)
                        .redirectErrorStream(true);
        isolate(builder.environment());
        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("release.sh가 60초 안에 끝나야 한다").isTrue();
        return run;
    }

    private void isolate(Map<String, String> env) {
        // 개발자의 git 설정(서명, 훅, 줄바꿈)이 결과를 바꾸지 않게 한다.
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("PATH", temp.resolve("bin") + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", temp.resolve("state").toString());
        env.put("HOME", temp.resolve("home").toString());
    }

    private String commitVersion(String version) throws IOException, InterruptedException {
        Files.writeString(origin.resolve("config.txt"), version);
        executable(origin.resolve("ops/deploy.sh"), FAKE_DEPLOY.formatted(version, version));
        executable(origin.resolve("ops/preflight.sh"), FAKE_PREFLIGHT.formatted(version));
        return commitAll(version);
    }

    private String commitFile(String path, String content)
            throws IOException, InterruptedException {
        Path file = origin.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return commitAll(path);
    }

    private String commitAll(String message) throws IOException, InterruptedException {
        git(origin, "add", "-A");
        git(
                origin,
                "-c",
                "user.name=t",
                "-c",
                "user.email=t@example.com",
                "commit",
                "-q",
                "-m",
                message);
        return git(origin, "rev-parse", "HEAD");
    }

    private String head() throws IOException, InterruptedException {
        return git(server, "rev-parse", "HEAD");
    }

    private void running(String tag) throws IOException {
        Files.writeString(temp.resolve("state/running"), tag);
    }

    private void containers(List<String> before, List<String> after) throws IOException {
        Files.write(temp.resolve("state/containers"), before);
        Files.write(temp.resolve("state/containers_after"), after);
    }

    private void preflightExits(int code) throws IOException {
        Files.writeString(temp.resolve("state/preflight_exit"), String.valueOf(code));
    }

    private List<String> preflights() throws IOException {
        return Files.readAllLines(temp.resolve("state/preflight.log"));
    }

    // 정한 git 명령은 진짜로 실행한 뒤(파일이 바뀐다) 실패로 끝내서, 일부만 적용되고 실패한 상황을 흉내 낸다.
    private void failingGit(String commands) throws IOException, InterruptedException {
        String realGit = which("git");
        executable(
                temp.resolve("bin/git"),
                """
                #!/bin/bash
                %s "$@"
                code=$?
                case "$1" in %s) exit 1 ;; esac
                exit "$code"
                """
                        .formatted(realGit, commands));
    }

    private void deployExits(int code) throws IOException {
        Files.writeString(temp.resolve("state/exit"), String.valueOf(code));
    }

    private List<String> calls() throws IOException {
        return Files.readAllLines(temp.resolve("state/calls.log"));
    }

    private String git(Path directory, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        ProcessBuilder builder =
                new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        isolate(builder.environment());
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.exitCode()).as("git %s: %s", List.of(args), run.output()).isZero();
        return run.output().strip();
    }

    private static String which(String command) throws IOException, InterruptedException {
        ProcessOutput run =
                ProcessOutput.run(new ProcessBuilder("bash", "-c", "command -v " + command), 10);
        return run.output().strip();
    }

    private static void executable(Path file, String script) throws IOException {
        Files.writeString(file, script);
        assertThat(file.toFile().setExecutable(true, false)).isTrue();
    }
}
