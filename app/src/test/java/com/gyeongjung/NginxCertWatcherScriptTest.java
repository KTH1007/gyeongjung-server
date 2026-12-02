package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// nginx 컨테이너가 시작 때 띄우는 인증서 감시(ops/nginx/docker-entrypoint.d/40-reload-on-cert-change.sh)의 시작 시점 약속을
// 지킨다.
// nginx는 호출 기록만 남기는 가짜로 바꾼다. 실제 nginx에서의 반영과 오류 처리는 ops/nginx/test/verify.sh가 확인한다.
class NginxCertWatcherScriptTest {

    private static final String FAKE_NGINX =
            """
            #!/bin/sh
            echo "nginx $*" >> "$FAKE_STATE/calls.log"
            exit 0
            """;

    // 읽기 전에 1초 기다린다. 기준 서명을 찍는 시점이 스크립트가 끝나기 전인지 뒤인지가 시험 결과로 드러나게 하려는 것이다.
    private static final String SLOW_CAT =
            """
            #!/bin/sh
            sleep 1
            exec /bin/cat "$@"
            """;

    // 맥에는 sha256sum이 없다.
    private static final String SHA256SUM =
            """
            #!/bin/sh
            if command -v shasum > /dev/null 2>&1; then exec shasum -a 256 "$@"; fi
            exec /usr/bin/sha256sum "$@"
            """;

    @TempDir Path temp;

    @AfterEach
    void stopWatcher() throws IOException {
        Path pidFile = temp.resolve("watcher.pid");
        if (Files.exists(pidFile)) {
            long pid = Long.parseLong(Files.readString(pidFile).trim());
            ProcessHandle.of(pid)
                    .ifPresent(handle -> {
                        handle.descendants().forEach(ProcessHandle::destroyForcibly);
                        handle.destroyForcibly();
                    });
        }
    }

    @Test
    void 기준_서명은_스크립트가_끝나기_전에_찍어서_그_뒤의_갱신을_놓치지_않는다() throws Exception {
        // given: nginx는 스크립트가 끝난 뒤에 시작해서 이 시점의 인증서를 읽는다
        Path certs = certs("CHAIN-A", "KEY-A");
        start(certs);

        // when: nginx가 읽은 뒤 갱신이 새 인증서를 넣는다
        Files.writeString(certs.resolve("fullchain.pem"), "CHAIN-B");
        Files.writeString(certs.resolve("privkey.pem"), "KEY-B");

        // then: 감시가 시작 때의 인증서와 비교해서 바뀐 것을 알아본다
        assertThat(waitForReload(10)).as("nginx -s reload 호출").isTrue();
    }

    @Test
    void 시작_때와_인증서가_같으면_재로드하지_않는다() throws Exception {
        // given
        Path certs = certs("CHAIN-A", "KEY-A");
        start(certs);

        // when: 확인 주기(1초)를 여러 번 지나게 둔다
        Thread.sleep(5000);

        // then
        assertThat(calls()).noneMatch(call -> call.contains("reload"));
    }

    // ---- 도우미 ----

    private Path certs(String chain, String key) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("certs"));
        Files.writeString(dir.resolve("fullchain.pem"), chain);
        Files.writeString(dir.resolve("privkey.pem"), key);
        return dir;
    }

    private void start(Path certs) throws IOException, InterruptedException {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        Path state = Files.createDirectories(temp.resolve("state"));
        Files.writeString(state.resolve("calls.log"), "");
        install(bin.resolve("nginx"), FAKE_NGINX);
        install(bin.resolve("cat"), SLOW_CAT);
        install(bin.resolve("sha256sum"), SHA256SUM);

        ProcessBuilder builder =
                new ProcessBuilder(
                                "sh",
                                RepositoryFiles.root()
                                        .resolve(
                                                "ops/nginx/docker-entrypoint.d/40-reload-on-cert-change.sh")
                                        .toString())
                        .redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.keySet().removeIf(name -> name.startsWith("CERT_") || name.startsWith("FAKE_"));
        env.put("PATH", bin + File.pathSeparator + System.getenv("PATH"));
        env.put("FAKE_STATE", state.toString());
        env.put("CERT_DIR", certs.toString());
        env.put("CERT_RELOAD_INTERVAL", "1");
        env.put("CERT_WATCH_PID_FILE", temp.resolve("watcher.pid").toString());

        ProcessOutput run = ProcessOutput.run(builder, 30);
        assertThat(run.finished()).as("스크립트는 감시를 띄우고 바로 끝나야 한다").isTrue();
        assertThat(run.exitCode()).isZero();
    }

    private boolean waitForReload(int seconds) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (calls().stream().anyMatch(call -> call.contains("reload"))) {
                return true;
            }
            Thread.sleep(200);
        }
        return false;
    }

    private List<String> calls() throws IOException {
        return Files.readAllLines(temp.resolve("state/calls.log"));
    }

    private static void install(Path file, String content) throws IOException {
        Files.writeString(file, content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }
}
