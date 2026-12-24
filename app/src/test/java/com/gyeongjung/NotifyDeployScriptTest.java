package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

// 배포 결과를 디스코드로 보내는 스크립트의 약속을 지킨다(#61). curl을 가짜로 바꿔 끼워서 실제로 보내지 않는다.
class NotifyDeployScriptTest {

    private static final String WEBHOOK = "https://discord.example/api/webhooks/1/SECRET";

    private static final String FAKE_CURL =
            """
            #!/bin/bash
            echo "$*" >> "$FAKE_STATE/args.log"
            cat > "$FAKE_STATE/stdin.txt"
            exit "${FAKE_CURL_EXIT:-0}"
            """;

    @Test
    void 종료_코드별로_무슨_일이_있었고_사람이_할_일이_있는지_알린다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Map<String, String> meanings =
                Map.of(
                        "0", "배포 성공",
                        "10", "서버는 바뀌지 않았다",
                        "12", "서버는 바뀌지 않았다",
                        "13", "이웃 컨테이너",
                        "20", "이전 버전으로 되돌렸다",
                        "30", "지금 확인해야 한다",
                        "255", "배포 결과를 확인하지 못했다",
                        "126", "명령을 거부했다",
                        "", "자동 배포 판단이나 이미지 빌드");

        // when
        Map<String, String> wrong = new HashMap<>();
        for (Map.Entry<String, String> entry : meanings.entrySet()) {
            Path dir = temp.resolve("c" + entry.getKey());
            ProcessOutput run = notify(dir, Map.of("DEPLOY_CODE", entry.getKey()));
            String content = content(dir);
            if (run.exitCode() != 0 || !content.contains(entry.getValue())) {
                wrong.put(entry.getKey(), content);
            }
        }

        // then
        assertThat(wrong).as("안내가 틀린 종료 코드").isEmpty();
    }

    // 배포 잡이 30분 시간 초과로 끊기면 종료 코드가 없다. 서버는 교체 중일 수 있다.
    @Test
    void 배포_잡이_끊겨_종료_코드가_없으면_서버가_그대로라고_하지_않는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        notify(temp, Map.of("DEPLOY_CODE", "", "DEPLOY_RESULT", "cancelled"));

        // then
        assertThat(content(temp)).contains("배포 결과를 확인하지 못했다").doesNotContain("바뀌지 않았다");
    }

    @Test
    void 커밋과_실행_주소를_담고_웹훅_주소는_명령_인자와_출력에_남기지_않는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        ProcessOutput run = notify(temp, Map.of("DEPLOY_CODE", "0"));

        // then
        assertThat(content(temp)).contains("2222222", "https://github.example/runs/1");
        assertThat(run.output()).doesNotContain("SECRET");
        assertThat(Files.readString(temp.resolve("state/args.log"))).doesNotContain("SECRET");
    }

    @Test
    void 바뀐_것이_없거나_웹훅이_없으면_보내지_않는다(@TempDir Path temp) throws IOException, InterruptedException {
        // when
        ProcessOutput nothing = notify(temp.resolve("a"), Map.of("DEPLOY_CODE", "4"));
        ProcessOutput noHook =
                notify(temp.resolve("b"), Map.of("DEPLOY_CODE", "20", "DISCORD_WEBHOOK_URL", ""));

        // then
        assertThat(nothing.exitCode()).isZero();
        assertThat(noHook.exitCode()).isZero();
        assertThat(noHook.output()).contains("웹훅이 없어서");
        assertThat(temp.resolve("a/state/args.log")).doesNotExist();
        assertThat(temp.resolve("b/state/args.log")).doesNotExist();
    }

    @Test
    void 보내지_못하면_실패로_끝난다(@TempDir Path temp) throws IOException, InterruptedException {
        // when & then
        assertThat(notify(temp, Map.of("DEPLOY_CODE", "0", "FAKE_CURL_EXIT", "22")).exitCode())
                .isEqualTo(1);
    }

    private static ProcessOutput notify(Path temp, Map<String, String> scenario)
            throws IOException, InterruptedException {
        Files.createDirectories(temp.resolve("state"));
        Path curl = Files.createDirectories(temp.resolve("bin")).resolve("curl");
        Files.writeString(curl, FAKE_CURL);
        assertThat(curl.toFile().setExecutable(true)).isTrue();
        ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                RepositoryFiles.root().resolve("ops/notify-deploy.sh").toString())
                        .redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("PATH", temp.resolve("bin") + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", temp.resolve("state").toString());
        env.put("DISCORD_WEBHOOK_URL", WEBHOOK);
        env.put("TAG", "2222222222222222222222222222222222222222");
        env.put("RUN_URL", "https://github.example/runs/1");
        env.putAll(scenario);
        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).isTrue();
        return run;
    }

    // 표준 입력으로 받은 JSON 본문을 읽는다. JSON은 YAML로도 읽힌다.
    private static String content(Path temp) throws IOException {
        String config = Files.readString(temp.resolve("state/stdin.txt"));
        String json = config.substring(config.indexOf('{'));
        Map<String, Object> body = new Yaml().load(json);
        assertThat(body).containsKey("allowed_mentions");
        return (String) body.get("content");
    }
}
