package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 자동 배포를 할지 정하는 게이트 스크립트(ops/auto-deploy-gate.sh)의 약속을 지킨다(#61). gh를 가짜로 바꿔 끼운다.
class AutoDeployGateScriptTest {

    private static final String HEAD = "1111111111111111111111111111111111111111";
    private static final String OTHER = "2222222222222222222222222222222222222222";

    // 저장소의 main 끝 커밋을 묻는 호출에 FAKE_MAIN_SHA로 답한다.
    private static final String FAKE_GH =
            """
            #!/bin/bash
            echo "$*" >> "$FAKE_STATE/gh.log"
            [ -n "${FAKE_GH_FAIL:-}" ] && exit 1
            echo "$FAKE_MAIN_SHA"
            """;

    @Test
    void 스위치가_정확히_true이고_main의_끝_커밋이면_배포한다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Gate gate = gate(temp, Map.of("AUTO_DEPLOY", "true", "FAKE_MAIN_SHA", HEAD));

        // then
        assertThat(gate.exitCode()).as(gate.output()).isZero();
        assertThat(gate.decision()).isEqualTo("deploy=true");
        assertThat(Files.readString(temp.resolve("state/gh.log")))
                .contains("repos/example/repo/commits/main");
    }

    @Test
    void 스위치는_대소문자까지_정확히_true여야_한다(@TempDir Path temp) throws IOException, InterruptedException {
        // when: 워크플로 표현식의 문자열 비교는 대소문자를 가리지 않아서 이 값들도 통과했다
        Map<String, String> decisions = new java.util.TreeMap<>();
        for (String value : new String[] {"TRUE", "True", "false", "", "1", " true"}) {
            Gate gate =
                    gate(
                            temp.resolve("v" + decisions.size()),
                            Map.of("AUTO_DEPLOY", value, "FAKE_MAIN_SHA", HEAD));
            decisions.put("[" + value + "]", gate.exitCode() + " " + gate.decision());
        }

        // then
        assertThat(decisions.values()).allMatch(result -> result.equals("0 deploy=false"));
    }

    @Test
    void main의_끝_커밋이_아니면_배포하지_않는다(@TempDir Path temp) throws IOException, InterruptedException {
        // when: 옛 커밋의 CI를 다시 돌린 경우와, CI가 도는 사이 다른 PR이 머지된 경우다. 더 새 커밋의 배포가 뒤따른다
        Gate gate = gate(temp, Map.of("AUTO_DEPLOY", "true", "FAKE_MAIN_SHA", OTHER));

        // then
        assertThat(gate.exitCode()).isZero();
        assertThat(gate.decision()).isEqualTo("deploy=false");
        assertThat(gate.output()).contains("main의 끝 커밋이 아니다");
    }

    @Test
    void 스위치가_꺼져_있으면_GitHub에_묻지도_않는다(@TempDir Path temp) throws IOException, InterruptedException {
        // when
        Gate gate = gate(temp, Map.of("AUTO_DEPLOY", "", "FAKE_GH_FAIL", "1"));

        // then
        assertThat(gate.exitCode()).isZero();
        assertThat(gate.decision()).isEqualTo("deploy=false");
        assertThat(temp.resolve("state/gh.log")).doesNotExist();
    }

    @Test
    void main의_끝_커밋을_알지_못하면_배포하지_않고_실패로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        Gate failed = gate(temp.resolve("a"), Map.of("AUTO_DEPLOY", "true", "FAKE_GH_FAIL", "1"));
        Gate garbage =
                gate(temp.resolve("b"), Map.of("AUTO_DEPLOY", "true", "FAKE_MAIN_SHA", "오류"));

        // then
        assertThat(failed.exitCode()).isEqualTo(1);
        assertThat(failed.decision()).isEqualTo("deploy=false");
        assertThat(garbage.exitCode()).isEqualTo(1);
        assertThat(garbage.decision()).isEqualTo("deploy=false");
    }

    private record Gate(int exitCode, String output, String decision) {}

    private static Gate gate(Path temp, Map<String, String> scenario)
            throws IOException, InterruptedException {
        Files.createDirectories(temp.resolve("state"));
        Path gh = Files.createDirectories(temp.resolve("bin")).resolve("gh");
        Files.writeString(gh, FAKE_GH);
        assertThat(gh.toFile().setExecutable(true)).isTrue();
        Path output = temp.resolve("github_output");
        ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                RepositoryFiles.root()
                                        .resolve("ops/auto-deploy-gate.sh")
                                        .toString())
                        .redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("PATH", temp.resolve("bin") + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", temp.resolve("state").toString());
        env.put("GITHUB_OUTPUT", output.toString());
        env.put("REPOSITORY", "example/repo");
        env.put("HEAD_SHA", HEAD);
        env.putAll(scenario);
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).isTrue();
        String decision = Files.exists(output) ? Files.readString(output).strip() : "";
        return new Gate(run.exitCode(), run.output(), decision);
    }
}
