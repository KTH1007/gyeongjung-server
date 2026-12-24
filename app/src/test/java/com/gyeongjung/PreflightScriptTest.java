package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 서버에서 배포 전에 돌리는 읽기 전용 사전 점검의 약속을 지킨다. docker, curl, df를 가짜로 바꿔 끼우고,
// 포트는 진짜 소켓으로 시험한다. 서버의 실제 상태는 서버에서 돌려 확인한다.
class PreflightScriptTest {

    private static final String REGISTRY = "ghcr.io/example";
    private static final String NEIGHBOR = "http://neighbor.test/actuator/health";
    private static final Pattern WRITE_WORDS =
            Pattern.compile(
                    "\\b(up|down|rm|rmi|pull|push|run|exec|stop|start|restart|build|create|kill|prune|volume|network)\\b");
    private static final String VALID_ENV =
            """
            COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml
            DB_USERNAME=gyeongjung
            DB_PASSWORD=secret
            GRAFANA_ADMIN_PASSWORD=secret
            CLOUDFLARE_CREDENTIALS_FILE=@CREDENTIALS@
            """;

    // 호출 기록은 FAKE_STATE/calls.log에 남긴다. FAKE_* 값으로 상황을 바꾼다.
    private static final String FAKE_DOCKER =
            """
            #!/bin/bash
            echo "docker $*" >> "$FAKE_STATE/calls.log"
            case "$1" in
              info)
                if [ -n "${FAKE_DOCKER_INFO_FAIL:-}" ]; then echo "Cannot connect to the Docker daemon" >&2; exit 1; fi
                echo /var/lib/docker
                ;;
              compose)
                shift
                if [ -n "${FAKE_COMPOSE_MISSING:-}" ]; then echo "unknown shorthand flag: 'p' in -p" >&2; exit 125; fi
                if [ "$1" = "-p" ]; then shift 2; fi
                case "$1" in
                  version)
                    echo "${FAKE_COMPOSE_VERSION:-v2.29.1}"
                    ;;
                  config)
                    if [ -n "${FAKE_CONFIG_FAIL:-}" ]; then echo "${FAKE_CONFIG_ERROR:-required variable DB_PASSWORD is missing a value}" >&2; exit 1; fi
                    ;;
                  ps)
                    [ -n "${FAKE_RUNNING:-}" ] && echo some-cid
                    ;;
                esac
                ;;
              manifest)
                case "$3" in *"${FAKE_MANIFEST_FAIL:-no-such-fail}"*) echo "no such manifest: $3" >&2; exit 1 ;; esac
                ;;
            esac
            exit 0
            """;

    private static final String FAKE_CURL =
            """
            #!/bin/bash
            echo "curl $*" >> "$FAKE_STATE/calls.log"
            case "$*" in
              *neighbor.test*) printf '%s' "${FAKE_NEIGHBOR_STATUS:-200}" ;;
              *)
                [ -n "${FAKE_REGISTRY_UNREACHABLE:-}" ] && exit 7
                printf '%s' "${FAKE_REGISTRY_STATUS:-401}"
                ;;
            esac
            """;

    private static final String FAKE_DF =
            """
            #!/bin/bash
            echo "df $*" >> "$FAKE_STATE/calls.log"
            echo "Filesystem 1024-blocks Used Available Capacity Mounted on"
            echo "/dev/sda1 47185920 19922944 ${FAKE_DF_AVAIL_KB:-27262976} 43% /"
            """;

    // python3는 배포 락(lock-run.py)이 fcntl을 불러올 수 있는지까지 본다. 실패는 FAKE_PYTHON_MISSING으로 흉내 낸다.
    private static final String FAKE_PYTHON =
            """
            #!/bin/bash
            echo "python3 $*" >> "$FAKE_STATE/calls.log"
            [ -z "${FAKE_PYTHON_MISSING:-}" ]
            """;

    @Test
    void 모든_조건이_맞으면_통과하고_0으로_끝난다(@TempDir Path temp) throws IOException, InterruptedException {
        // when
        Result result = preflight(temp, Map.of(), "2222222");

        // then
        assertThat(result.exitCode()).isZero();
        assertThat(result.failures()).isEmpty();
        assertThat(result.output()).contains("사전 점검 통과");
    }

    @Test
    void 읽기_전용_명령만_부른다(@TempDir Path temp) throws IOException, InterruptedException {
        // when
        Result result = preflight(temp, Map.of("NEIGHBOR_HEALTH_URL", NEIGHBOR), "2222222");

        // then
        List<String> writes =
                result.calls().stream().filter(call -> WRITE_WORDS.matcher(call).find()).toList();
        assertThat(result.calls()).as("점검이 명령을 불러야 한다").isNotEmpty();
        assertThat(writes).as("서버 상태를 바꿀 수 있는 명령").isEmpty();
    }

    @Test
    void Compose가_2_24_미만이거나_없으면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given: "2.9.0"을 문자열로 비교하면 "2.24"보다 크게 나온다
        List<String> tooOld = List.of("2.23.9", "v2.9.0", "1.29.2");
        List<String> enough = List.of("2.24.0", "v2.24.5", "2.40.1", "v5.1.1");

        // when
        List<String> accepted = new ArrayList<>();
        List<String> rejected = new ArrayList<>();
        for (int i = 0; i < tooOld.size(); i++) {
            Result result =
                    preflight(
                            temp.resolve("old" + i), Map.of("FAKE_COMPOSE_VERSION", tooOld.get(i)));
            if (!hasFailure(result, "Compose")) {
                accepted.add(tooOld.get(i));
            }
        }
        for (int i = 0; i < enough.size(); i++) {
            Result result =
                    preflight(
                            temp.resolve("ok" + i), Map.of("FAKE_COMPOSE_VERSION", enough.get(i)));
            if (hasFailure(result, "Compose")) {
                rejected.add(enough.get(i));
            }
        }
        Result missing = preflight(temp.resolve("missing"), Map.of("FAKE_COMPOSE_MISSING", "1"));

        // then
        assertThat(accepted).as("너무 낮은데 통과한 버전").isEmpty();
        assertThat(rejected).as("충분한데 실패한 버전").isEmpty();
        assertThat(hasFailure(missing, "Compose")).isTrue();
    }

    @Test
    void Compose가_없으면_compose_설정은_점검하지_않고_건너뛴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when: 진짜 docker는 compose 플러그인이 없으면 모든 compose 명령이 실패한다
        Result result = preflight(temp, Map.of("FAKE_COMPOSE_MISSING", "1"));

        // then: 같은 원인으로 실패가 둘 나오면 진짜 문제를 찾기 어렵다
        assertThat(result.failures()).hasSize(1);
        assertThat(hasFailure(result, "Compose")).isTrue();
        assertThat(result.output()).contains("SKIP compose 설정");
    }

    @Test
    void Docker_데몬에_접근하지_못하면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // when
        Result result = preflight(temp, Map.of("FAKE_DOCKER_INFO_FAIL", "1"));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(hasFailure(result, "Docker")).isTrue();
    }

    @Test
    void 포트가_이미_쓰이고_있으면_실패하고_우리_스택이_이미_떠_있으면_건너뛴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        try (ServerSocket busy = new ServerSocket(0)) {
            // given
            Map<String, String> occupied =
                    Map.of("PREFLIGHT_PORTS", String.valueOf(busy.getLocalPort()));
            Map<String, String> ours = new LinkedHashMap<>(occupied);
            ours.put("FAKE_RUNNING", "1");

            // when
            Result conflict = preflight(temp.resolve("conflict"), occupied);
            Result redeploy = preflight(temp.resolve("redeploy"), ours);

            // then
            assertThat(hasFailure(conflict, "포트")).isTrue();
            assertThat(hasFailure(redeploy, "포트")).isFalse();
            assertThat(redeploy.output()).contains("SKIP 포트");
        }
    }

    @Test
    void 디스크_여유가_기준_미만이면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // when: 기본 기준은 8GB(8388608KB)다. 단위 변환 실수를 잡으려고 경계 값으로 본다
        Result enough = preflight(temp.resolve("enough"), Map.of("FAKE_DF_AVAIL_KB", "8388608"));
        Result less = preflight(temp.resolve("less"), Map.of("FAKE_DF_AVAIL_KB", "8388607"));

        // then
        assertThat(hasFailure(enough, "디스크")).isFalse();
        assertThat(hasFailure(less, "디스크")).isTrue();
    }

    @Test
    void 가용_메모리가_기준_미만이면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // when: 기본 기준은 4096MB(4194304KB)다
        Result enough =
                preflight(
                        temp.resolve("enough"),
                        Map.of("MEMINFO_FILE", meminfo(temp.resolve("m1"), 4_194_304)));
        Result less =
                preflight(
                        temp.resolve("less"),
                        Map.of("MEMINFO_FILE", meminfo(temp.resolve("m2"), 4_194_303)));

        // then
        assertThat(hasFailure(enough, "메모리")).isFalse();
        assertThat(hasFailure(less, "메모리")).isTrue();
    }

    @Test
    void 서버_env가_잘못되면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Map<String, Path> broken = brokenEnvFiles(temp);

        // when
        List<String> accepted = new ArrayList<>();
        int i = 0;
        for (Map.Entry<String, Path> entry : broken.entrySet()) {
            Result result =
                    preflight(
                            temp.resolve("run" + i++),
                            Map.of("ENV_FILE", entry.getValue().toString()));
            if (!hasFailure(result, ".env")) {
                accepted.add(entry.getKey());
            }
        }

        // then
        assertThat(accepted).as("잘못된 .env를 통과시킨 경우").isEmpty();
    }

    @Test
    void 로컬용과_시험용_오버레이가_COMPOSE_FILE에_있으면_실패하고_알림_오버레이는_통과한다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given: 저장소에 있는 로컬용과 시험용 오버레이를 전부 모은다. 새로 생겨도 자동으로 포함된다.
        List<String> overlays = testOnlyOverlays();
        Path alerting =
                brokenEnv(temp, "alerting", "prod.yml", "prod.yml:docker-compose.alerting.yml");

        // when
        List<String> accepted = acceptedOverlays(temp, overlays);
        Result withAlerting =
                preflight(temp.resolve("alerting-run"), Map.of("ENV_FILE", alerting.toString()));

        // then
        assertThat(overlays)
                .as("저장소의 로컬용과 시험용 오버레이")
                .contains(
                        "docker-compose.local.yml",
                        "docker-compose.nginx-test.yml",
                        "docker-compose.backup-test.yml");
        assertThat(accepted).as("통과시킨 오버레이").isEmpty();
        assertThat(hasFailure(withAlerting, ".env")).isFalse();
    }

    @Test
    void python3가_없거나_실행되지_않으면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // when: 배포 락(lock-run.py)과 롤링(rolling.sh)이 python3를 쓴다
        Result ready = preflight(temp.resolve("ready"), Map.of());
        Result missing = preflight(temp.resolve("missing"), Map.of("FAKE_PYTHON_MISSING", "1"));

        // then: 실패가 다른 점검으로 번지지 않고 이 점검 하나로만 나온다
        assertThat(ready.calls()).contains("python3 -c import fcntl");
        assertThat(hasFailure(ready, "python3")).isFalse();
        assertThat(hasFailure(missing, "python3")).isTrue();
        assertThat(missing.failures()).hasSize(1);
    }

    @Test
    void compose_설정이_잘못되면_실패하고_이유를_보여준다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result result = preflight(temp, Map.of("FAKE_CONFIG_FAIL", "1"));

        // then
        assertThat(hasFailure(result, "compose 설정")).isTrue();
        assertThat(result.output()).contains("DB_PASSWORD");
    }

    // 사전 점검의 출력은 공개된 워크플로 로그로 간다. compose는 .env를 읽다 실패하면 그 줄의 값을 오류에 그대로 넣는다.
    @Test
    void compose_오류에_섞인_env의_값은_보여주지_않는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result result =
                preflight(
                        temp,
                        Map.of(
                                "FAKE_CONFIG_FAIL",
                                "1",
                                "FAKE_CONFIG_ERROR",
                                "failed to read .env: line 7: unterminated quoted value 'FAKE-SECRET"));

        // then
        assertThat(hasFailure(result, "compose 설정")).isTrue();
        assertThat(result.output()).doesNotContain("FAKE-SECRET");
    }

    @Test
    void 레지스트리에_닿지_못하거나_이상한_응답이면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given: 인증 전에는 401이 정상이다
        List<String> fine = List.of("200", "401");
        List<String> bad = List.of("500", "404", "000");

        // when
        List<String> wrong = new ArrayList<>();
        for (String status : fine) {
            Result result =
                    preflight(temp.resolve("f" + status), Map.of("FAKE_REGISTRY_STATUS", status));
            if (hasFailure(result, "레지스트리")) {
                wrong.add("정상인데 실패: " + status);
            }
        }
        for (String status : bad) {
            Result result =
                    preflight(temp.resolve("b" + status), Map.of("FAKE_REGISTRY_STATUS", status));
            if (!hasFailure(result, "레지스트리")) {
                wrong.add("이상한데 통과: " + status);
            }
        }
        Result unreachable =
                preflight(temp.resolve("unreachable"), Map.of("FAKE_REGISTRY_UNREACHABLE", "1"));

        // then
        assertThat(wrong).isEmpty();
        assertThat(hasFailure(unreachable, "레지스트리")).isTrue();
    }

    @Test
    void 태그를_주면_앱과_백업_이미지가_있는지_확인하고_없으면_실패한다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result found = preflight(temp.resolve("found"), Map.of(), "2222222");
        Result missing =
                preflight(
                        temp.resolve("missing"),
                        Map.of("FAKE_MANIFEST_FAIL", "2222222"),
                        "2222222");
        Result noTag = preflight(temp.resolve("notag"), Map.of());

        // then
        assertThat(found.calls())
                .contains(
                        "docker manifest inspect " + REGISTRY + "/gyeongjung-server:2222222",
                        "docker manifest inspect " + REGISTRY + "/gyeongjung-backup:2222222");
        assertThat(hasFailure(missing, "이미지 태그")).isTrue();
        assertThat(noTag.output()).contains("SKIP 이미지 태그");
    }

    @Test
    void 이웃_서비스가_정상이_아니면_실패하고_지정하지_않으면_건너뛴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result healthy = preflight(temp.resolve("ok"), Map.of("NEIGHBOR_HEALTH_URL", NEIGHBOR));
        Result sick =
                preflight(
                        temp.resolve("sick"),
                        Map.of("NEIGHBOR_HEALTH_URL", NEIGHBOR, "FAKE_NEIGHBOR_STATUS", "500"));
        Result none = preflight(temp.resolve("none"), Map.of());

        // then
        assertThat(hasFailure(healthy, "이웃 서비스")).isFalse();
        assertThat(hasFailure(sick, "이웃 서비스")).isTrue();
        assertThat(none.output()).contains("SKIP 이웃 서비스");
    }

    // 서버의 강제 명령은 환경변수를 비우고 실행하므로(env -i) 운영에서는 .env에서 읽지 않으면 이 점검이 한 번도 돌지 않는다.
    @Test
    void 이웃_서비스_주소를_환경변수로_주지_않으면_env_파일에서_읽는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path withNeighbor =
                env(
                        temp.resolve("with"),
                        VALID_ENV + "NEIGHBOR_HEALTH_URL=" + NEIGHBOR + "\n",
                        "rw-------");

        // when
        Result healthy = preflight(temp.resolve("ok"), Map.of("ENV_FILE", withNeighbor.toString()));
        Result sick =
                preflight(
                        temp.resolve("sick"),
                        Map.of("ENV_FILE", withNeighbor.toString(), "FAKE_NEIGHBOR_STATUS", "500"));

        // then
        assertThat(healthy.output()).contains("OK   이웃 서비스");
        assertThat(hasFailure(sick, "이웃 서비스")).isTrue();
    }

    @Test
    void env_파일의_주석_처리된_이웃_서비스_주소는_읽지_않는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given: .env.example처럼 예시를 주석으로 둔 파일, 그리고 이름이 비슷한 다른 키
        Path commented =
                env(
                        temp.resolve("commented"),
                        VALID_ENV
                                + "# NEIGHBOR_HEALTH_URL="
                                + NEIGHBOR
                                + "\nOLD_NEIGHBOR_HEALTH_URL="
                                + NEIGHBOR
                                + "\n",
                        "rw-------");

        // when
        Result result = preflight(temp.resolve("run"), Map.of("ENV_FILE", commented.toString()));

        // then
        assertThat(result.output()).contains("SKIP 이웃 서비스");
        assertThat(result.calls()).noneMatch(call -> call.contains("neighbor.test"));
    }

    @Test
    void env_파일에_이웃_서비스_주소가_여러_줄이면_마지막_줄을_쓴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given: docker compose도 같은 키가 겹치면 마지막 값을 쓴다
        Path twice =
                env(
                        temp.resolve("twice"),
                        VALID_ENV
                                + "NEIGHBOR_HEALTH_URL=http://neighbor.test/first\n"
                                + "NEIGHBOR_HEALTH_URL=http://neighbor.test/last\n",
                        "rw-------");

        // when
        Result result = preflight(temp.resolve("run"), Map.of("ENV_FILE", twice.toString()));

        // then
        assertThat(result.calls()).anyMatch(call -> call.contains("neighbor.test/last"));
        assertThat(result.calls()).noneMatch(call -> call.contains("neighbor.test/first"));
    }

    // Compose가 같은 값으로 읽는 표기다(2026-11-30 Compose 5.1.1로 확인). 읽지 못하면 주소가 있는데도 이 점검을 조용히 건너뛴다.
    @Test
    void 이웃_서비스_주소는_Compose가_읽는_여러_표기를_같은_값으로_읽는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Map<String, String> expectedUrlByNotation = neighborNotations();

        // when
        List<String> unreadable = new ArrayList<>();
        int run = 0;
        for (Map.Entry<String, String> entry : expectedUrlByNotation.entrySet()) {
            Path file =
                    env(temp.resolve("env" + run), VALID_ENV + entry.getKey() + "\n", "rw-------");
            Result result =
                    preflight(temp.resolve("run" + run), Map.of("ENV_FILE", file.toString()));
            if (result.calls().stream().noneMatch(call -> call.endsWith(" " + entry.getValue()))) {
                unreadable.add(entry.getKey());
            }
            run++;
        }

        // then
        assertThat(unreadable).as("읽지 못한 표기").isEmpty();
    }

    @Test
    void 필수_값도_Compose가_읽는_여러_표기로_써도_통과한다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path file =
                env(
                        temp.resolve("notations"),
                        """
                        export COMPOSE_FILE = docker-compose.yml:docker-compose.prod.yml
                        DB_USERNAME="gyeongjung"
                        DB_PASSWORD='secret' # 앱 계정
                          GRAFANA_ADMIN_PASSWORD = secret
                        """,
                        "rw-------");

        // when
        Result result = preflight(temp.resolve("run"), Map.of("ENV_FILE", file.toString()));

        // then
        assertThat(result.output()).contains("OK   .env");
    }

    @Test
    void 따옴표만_있는_빈_값은_비어_있다고_본다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        List<String> emptyNotations = List.of("DB_PASSWORD=\"\"", "DB_PASSWORD=''", "DB_PASSWORD=");
        List<String> accepted = new ArrayList<>();
        int run = 0;

        // when
        for (String notation : emptyNotations) {
            Path file =
                    env(
                            temp.resolve("env" + run),
                            VALID_ENV.replace("DB_PASSWORD=secret", notation),
                            "rw-------");
            Result result =
                    preflight(temp.resolve("run" + run), Map.of("ENV_FILE", file.toString()));
            if (!hasFailure(result, ".env")) {
                accepted.add(notation);
            }
            run++;
        }

        // then
        assertThat(accepted).as("비어 있는데 통과한 표기").isEmpty();
    }

    @Test
    void 이웃_서비스_주소가_환경변수와_env_파일에_모두_있으면_환경변수를_쓴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path withNeighbor =
                env(
                        temp.resolve("with"),
                        VALID_ENV + "NEIGHBOR_HEALTH_URL=http://neighbor.test/from-file\n",
                        "rw-------");

        // when
        Result result =
                preflight(
                        temp.resolve("run"),
                        Map.of(
                                "ENV_FILE",
                                withNeighbor.toString(),
                                "NEIGHBOR_HEALTH_URL",
                                NEIGHBOR));

        // then
        assertThat(result.calls()).anyMatch(call -> call.contains("neighbor.test/actuator/health"));
        assertThat(result.calls()).noneMatch(call -> call.contains("from-file"));
    }

    @Test
    void 하나가_실패해도_나머지를_끝까지_점검해서_모두_보여준다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Map<String, String> scenario =
                Map.of(
                        "FAKE_COMPOSE_VERSION", "2.9.0",
                        "FAKE_DF_AVAIL_KB", "1000",
                        "FAKE_CONFIG_FAIL", "1");

        // when
        Result result = preflight(temp, scenario, "2222222");

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.failures()).hasSize(3);
        assertThat(result.output()).contains("사전 점검 실패 (3개)");
    }

    @Test
    void 태그_형식이_올바르지_않으면_아무것도_점검하지_않고_2로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result latest = preflight(temp.resolve("latest"), Map.of(), "latest");
        Result shortTag = preflight(temp.resolve("short"), Map.of(), "abc");

        // then
        assertThat(latest.exitCode()).isEqualTo(2);
        assertThat(shortTag.exitCode()).isEqualTo(2);
        assertThat(latest.calls()).isEmpty();
    }

    @Test
    void 토큰_파일이_없거나_이상하면_실패한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Map<String, Path> broken = brokenCredentialEnvs(temp.resolve("envs"));

        // when
        List<String> accepted = new ArrayList<>();
        int run = 0;
        for (Map.Entry<String, Path> entry : broken.entrySet()) {
            Result result =
                    preflight(
                            temp.resolve("run-" + run++),
                            Map.of("ENV_FILE", entry.getValue().toString()));
            if (!hasFailure(result, "토큰 파일")) {
                accepted.add(entry.getKey());
            }
        }

        // then
        // 값이 비면 compose가 /dev/null을, 없는 경로면 폴더를 만들어 마운트해서 갱신 컨테이너가 토큰 없이 돌고, 알림은 갱신이 이미
        // 어긋난 뒤에 온다. 배포 전에 막는다.
        assertThat(accepted).as("실패해야 하는데 통과한 경우").isEmpty();
    }

    @Test
    void 토큰_파일의_내용은_결과에_나오지_않는다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        String secret = "SECRET-TOKEN-VALUE-123";
        String content = "dns_cloudflare_api_token = " + secret + "\n";

        // when
        Result passing = preflightWithCredentials(temp, "a", content, "rw-------");
        Result failing = preflightWithCredentials(temp, "b", content, "rw-r--r--");

        // then
        assertThat(hasFailure(passing, "토큰 파일")).isFalse();
        assertThat(hasFailure(failing, "토큰 파일")).isTrue();
        assertThat(passing.output() + failing.output()).doesNotContain(secret);
    }

    @Test
    void 심볼릭_링크가_가리키는_토큰_파일은_링크_대상의_권한으로_점검한다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        String content = "dns_cloudflare_api_token = x\n";

        // when
        Result tight = preflightWithLinkedCredentials(temp, "a", content, "rw-------");
        Result loose = preflightWithLinkedCredentials(temp, "b", content, "rw-r--r--");

        // then
        // 링크 자체의 권한은 항상 lrwxrwxrwx다. 링크를 읽으면 600 파일을 가리키는 정상 설정도 막히고(발급 스크립트는 링크 대상을
        // 검사해서 통과시킨다), 대상이 느슨한 것을 링크의 권한으로 잡는 것은 틀린 이유로 맞는 결과다(#70 리뷰).
        assertThat(hasFailure(tight, "토큰 파일")).isFalse();
        assertThat(hasFailure(loose, "토큰 파일")).isTrue();
    }

    @Test
    void env가_없으면_토큰_파일은_실패로_세지_않고_건너뛴다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Result result = preflight(temp, Map.of("ENV_FILE", temp.resolve("none.env").toString()));

        // then
        // .env 실패 하나로 보여 준다. 같은 원인을 둘로 세면 진짜 원인을 찾기 어렵다.
        assertThat(hasFailure(result, ".env")).isTrue();
        assertThat(hasFailure(result, "토큰 파일")).isFalse();
    }

    private static Map<String, Path> brokenEnvFiles(Path temp) throws IOException {
        Map<String, Path> broken = new LinkedHashMap<>();
        broken.put("파일 없음", temp.resolve("none.env"));
        broken.put("비밀번호가 비어 있음", brokenEnv(temp, "a", "DB_PASSWORD=secret", "DB_PASSWORD="));
        broken.put("필수 키 없음", brokenEnv(temp, "b", "GRAFANA_ADMIN_PASSWORD=secret\n", ""));
        broken.put("prod 오버레이 없음", brokenEnv(temp, "c", ":docker-compose.prod.yml", ""));
        broken.put(
                "local 오버레이 포함",
                brokenEnv(temp, "d", "prod.yml", "prod.yml:docker-compose.local.yml"));
        broken.put("권한 644", env(temp.resolve("e"), VALID_ENV, "rw-r--r--"));
        return broken;
    }

    private static Path credentials(Path dir, String content, String permissions)
            throws IOException {
        Path file =
                Files.writeString(Files.createDirectories(dir).resolve("cloudflare.ini"), content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions));
        return file;
    }

    // 토큰 파일 줄만 바꾼 .env. 파일 이름은 폴더마다 cloudflare.ini다.
    private static Path envWithCredentialsLine(Path temp, String dir, String line)
            throws IOException {
        return env(
                temp.resolve(dir),
                VALID_ENV.replace("CLOUDFLARE_CREDENTIALS_FILE=@CREDENTIALS@\n", line),
                "rw-------");
    }

    // 토큰 파일을 name 폴더(.env 폴더 밖)에 만들어 가리키는 .env. env()가 .env 옆에 정상 cloudflare.ini를 만들어서 같은 폴더에 두면
    // 변형 파일을 덮어쓰므로 폴더를 나눈다.
    private static Path envWithCredentialsFile(
            Path temp, String name, String content, String permissions) throws IOException {
        Path file = credentials(temp.resolve("cred-" + name), content, permissions);
        return envWithCredentialsLine(temp, name, "CLOUDFLARE_CREDENTIALS_FILE=" + file + "\n");
    }

    private static Result preflightWithCredentials(
            Path temp, String name, String content, String permissions)
            throws IOException, InterruptedException {
        Path env = envWithCredentialsFile(temp.resolve("envs"), name, content, permissions);
        return preflight(temp.resolve("run-" + name), Map.of("ENV_FILE", env.toString()));
    }

    // 토큰 파일은 대상 폴더에 만들고, .env는 다른 폴더의 심볼릭 링크를 가리킨다.
    private static Result preflightWithLinkedCredentials(
            Path temp, String name, String content, String permissions)
            throws IOException, InterruptedException {
        Path target = credentials(temp.resolve("target-" + name), content, permissions);
        Path link = Files.createDirectories(temp.resolve("link-" + name)).resolve("cloudflare.ini");
        Files.createSymbolicLink(link, target);
        Path env =
                envWithCredentialsLine(
                        temp.resolve("envs"), name, "CLOUDFLARE_CREDENTIALS_FILE=" + link + "\n");
        return preflight(temp.resolve("run-" + name), Map.of("ENV_FILE", env.toString()));
    }

    private static Map<String, Path> brokenCredentialEnvs(Path temp) throws IOException {
        Map<String, Path> broken = new LinkedHashMap<>();
        broken.put("키 없음", envWithCredentialsLine(temp, "k", ""));
        broken.put("빈 값", envWithCredentialsLine(temp, "v", "CLOUDFLARE_CREDENTIALS_FILE=\n"));
        String missing = "CLOUDFLARE_CREDENTIALS_FILE=" + temp.resolve("m/no-such.ini") + "\n";
        broken.put("없는 경로", envWithCredentialsLine(temp, "m", missing));
        String folder = "CLOUDFLARE_CREDENTIALS_FILE=" + temp.resolve("d") + "\n";
        broken.put("폴더", envWithCredentialsLine(temp, "d", folder));
        String relative = "CLOUDFLARE_CREDENTIALS_FILE=cloudflare.ini\n";
        broken.put("상대 경로", envWithCredentialsLine(temp, "r", relative));
        broken.put(
                "/dev/null",
                envWithCredentialsLine(temp, "n", "CLOUDFLARE_CREDENTIALS_FILE=/dev/null\n"));
        broken.putAll(brokenCredentialFileEnvs(temp));
        return broken;
    }

    private static Map<String, Path> brokenCredentialFileEnvs(Path temp) throws IOException {
        Map<String, Path> broken = new LinkedHashMap<>();
        String token = "dns_cloudflare_api_token = x\n";
        broken.put("권한 644", envWithCredentialsFile(temp, "p", token, "rw-r--r--"));
        String noValue = "dns_cloudflare_api_token =\n";
        broken.put("토큰 값이 없음", envWithCredentialsFile(temp, "e", noValue, "rw-------"));
        broken.put("빈 파일", envWithCredentialsFile(temp, "z", "", "rw-------"));
        return broken;
    }

    private static Path brokenEnv(Path temp, String dir, String from, String to)
            throws IOException {
        return env(temp.resolve(dir), VALID_ENV.replace(from, to), "rw-------");
    }

    private static List<String> testOnlyOverlays() throws IOException {
        try (Stream<Path> files = Files.list(RepositoryFiles.root())) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.matches("docker-compose\\.(local|.+-test)\\.yml"))
                    .sorted()
                    .toList();
        }
    }

    // COMPOSE_FILE에 오버레이를 하나씩 더해 점검을 돌리고, 실패해야 하는데 통과한 것을 모은다.
    private static List<String> acceptedOverlays(Path temp, List<String> overlays)
            throws IOException, InterruptedException {
        List<String> accepted = new ArrayList<>();
        for (int i = 0; i < overlays.size(); i++) {
            Path env = brokenEnv(temp, "o" + i, "prod.yml", "prod.yml:" + overlays.get(i));
            Result result = preflight(temp.resolve("run" + i), Map.of("ENV_FILE", env.toString()));
            if (!hasFailure(result, ".env")) {
                accepted.add(overlays.get(i));
            }
        }
        return accepted;
    }

    private static boolean hasFailure(Result result, String label) {
        return result.failures().stream().anyMatch(line -> line.startsWith("FAIL " + label));
    }

    // 표기와, Compose가 그 표기에서 읽는 주소의 짝이다.
    private static Map<String, String> neighborNotations() {
        Map<String, String> expectedUrlByNotation = new LinkedHashMap<>();
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL = " + NEIGHBOR, NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "\"", NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL='" + NEIGHBOR + "'", NEIGHBOR);
        expectedUrlByNotation.put("export NEIGHBOR_HEALTH_URL=" + NEIGHBOR, NEIGHBOR);
        expectedUrlByNotation.put("  NEIGHBOR_HEALTH_URL=" + NEIGHBOR, NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=" + NEIGHBOR + " # 이웃 서비스", NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "\" # 이웃 서비스", NEIGHBOR);
        // 주석 안의 따옴표를 값으로 끌어들이면 정상 서비스도 점검에 실패한다. 닫는 따옴표는 첫 번째 이스케이프되지 않은 것이다
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "\" # \"probe\"", NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL='" + NEIGHBOR + "' # 'probe'", NEIGHBOR);
        // Compose는 닫는 따옴표 뒤의 나머지를, 공백 없이 붙은 것까지 값에서 뺀다
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "\" extra", NEIGHBOR);
        expectedUrlByNotation.put("NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "\"#tail", NEIGHBOR);
        // 큰따옴표 안의 \"는 따옴표 문자다
        expectedUrlByNotation.put(
                "NEIGHBOR_HEALTH_URL=\"" + NEIGHBOR + "?q=\\\"1\\\"\"", NEIGHBOR + "?q=\"1\"");
        // 값 안에서 공백 없이 붙은 #은 주석이 아니라 값의 일부다
        expectedUrlByNotation.put(
                "NEIGHBOR_HEALTH_URL=" + NEIGHBOR + "#fragment", NEIGHBOR + "#fragment");
        return expectedUrlByNotation;
    }

    private record Result(int exitCode, String output, List<String> calls) {
        List<String> failures() {
            return output.lines().filter(line -> line.startsWith("FAIL ")).toList();
        }
    }

    private static Result preflight(Path temp, Map<String, String> scenario, String... args)
            throws IOException, InterruptedException {
        Path state = prepareFakes(temp);

        List<String> command = new ArrayList<>();
        command.add("bash");
        command.add(RepositoryFiles.root().resolve("ops/preflight.sh").toString());
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        configure(builder.environment(), temp, scenario);

        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("preflight.sh가 60초 안에 끝나야 한다").isTrue();
        return new Result(
                run.exitCode(), run.output(), Files.readAllLines(state.resolve("calls.log")));
    }

    private static Path prepareFakes(Path temp) throws IOException {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        Path state = Files.createDirectories(temp.resolve("state"));
        Files.createFile(state.resolve("calls.log"));
        install(bin.resolve("docker"), FAKE_DOCKER);
        install(bin.resolve("curl"), FAKE_CURL);
        install(bin.resolve("df"), FAKE_DF);
        install(bin.resolve("python3"), FAKE_PYTHON);
        return state;
    }

    private static void configure(Map<String, String> env, Path temp, Map<String, String> scenario)
            throws IOException {
        // 개발자의 셸에 설정된 값이 시험 결과를 바꾸지 않게 지운다.
        env.keySet()
                .removeIf(name ->
                        name.startsWith("COMPOSE_")
                                || name.startsWith("FAKE_")
                                || name.startsWith("PREFLIGHT_")
                                || name.startsWith("MIN_FREE_")
                                || name.startsWith("NEIGHBOR_")
                                || "IMAGE_REGISTRY".equals(name)
                                || "ENV_FILE".equals(name)
                                || "MEMINFO_FILE".equals(name));
        env.put("PATH", temp.resolve("bin") + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", temp.resolve("state").toString());
        env.put("IMAGE_REGISTRY", REGISTRY);
        env.put("PREFLIGHT_PORTS", String.valueOf(FreePort.pick()));
        env.put("ENV_FILE", env(temp.resolve("default"), VALID_ENV, "rw-------").toString());
        env.put("MEMINFO_FILE", meminfo(temp.resolve("mem"), 8_000_000));
        env.putAll(scenario);
    }

    // @CREDENTIALS@는 같은 폴더에 만든 정상 토큰 파일의 경로로 바뀐다. 토큰 파일을 따로 시험하는 쪽은 이 줄을 바꿔 쓴다.
    private static Path env(Path dir, String content, String permissions) throws IOException {
        Path credentials =
                credentials(dir, "dns_cloudflare_api_token = test-token-value\n", "rw-------");
        Path file =
                Files.writeString(
                        Files.createDirectories(dir).resolve(".env"),
                        content.replace("@CREDENTIALS@", credentials.toString()));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(permissions));
        return file;
    }

    private static String meminfo(Path dir, long availableKb) throws IOException {
        Path file = Files.createDirectories(dir).resolve("meminfo");
        Files.writeString(
                file, "MemTotal:       24000000 kB\nMemAvailable:   " + availableKb + " kB\n");
        return file.toString();
    }

    private static void install(Path file, String script) throws IOException {
        Files.writeString(file, script);
        assertThat(file.toFile().setExecutable(true))
                .as("가짜 %s를 실행 가능하게 만든다", file.getFileName())
                .isTrue();
    }
}
