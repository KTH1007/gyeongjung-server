package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// backup.sh는 가짜로 바꿔 끼운다. 진짜 mysqldump와 rclone이 멈추는 경우는 서버에서 확인한다.
class BackupLoopScriptTest {

    private static final String FAKE_BACKUP =
            """
            #!/bin/bash
            echo start >> "$FAKE_STATE/starts.log"
            case "${FAKE_MODE:-ok}" in
              hang)
                touch -t 202001010000 "$BACKUP_DIR/.gyeongjung-test.partial"
                touch "$BACKUP_DIR/.gyeongjung-deploying.partial"
                ( sleep 3; touch "$FAKE_STATE/child-survived" ) &
                wait ;;
              ignore-term)
                # TERM을 무시하는 백업(자식도 같은 설정을 물려받는다). KILL로만 끝낼 수 있다.
                trap '' TERM
                sleep 30 & wait ;;
              leftover)
                # 전에 강제로 끝난 백업이 남긴 파일
                touch -t 202001010000 "$BACKUP_DIR/.gyeongjung-test.partial"
                exit 0 ;;
              fail) exit 1 ;;
              *) exit 0 ;;
            esac
            """;

    // 이 컴퓨터(macOS)에는 GNU timeout이 없다. 운영 컨테이너(mysql:8.4)와 CI(Ubuntu)에는 있어서 거기서는 진짜가 쓰인다.
    // 없을 때만 같은 동작(프로세스 그룹에 TERM, 종료 코드 124)의 대체를 시험용 PATH에 둔다.
    private static final String TIMEOUT_SHIM =
            """
            #!/usr/bin/perl
            use POSIX ":sys_wait_h";
            my $k = 0;
            while ($ARGV[0] =~ /^-/) { my $o = shift; $k = shift if $o eq '-k'; }
            my $secs = shift; my $pid = fork();
            if ($pid == 0) { setpgrp(0, 0); exec @ARGV or exit 127; }
            $SIG{ALRM} = sub {
              kill 'TERM', -$pid;
              if ($k == 0) { waitpid($pid, 0); exit 124; }
              for (1 .. $k * 10) { exit 124 if waitpid($pid, WNOHANG) == $pid; select(undef, undef, undef, 0.1); }
              kill 'KILL', -$pid; waitpid($pid, 0); exit 137;
            };
            alarm $secs; waitpid($pid, 0); exit($? >> 8);
            """;

    @TempDir Path temp;

    private Process loop;
    private final List<String> lines = new CopyOnWriteArrayList<>();

    @AfterEach
    void stopLoop() {
        if (loop != null) {
            loop.destroyForcibly();
        }
    }

    @Test
    void 백업이_시간_상한을_넘기면_중단하고_다음_일정을_기다린다() throws Exception {
        // given
        start(Map.of("FAKE_MODE", "hang", "BACKUP_TIMEOUT_SECONDS", "1"));

        // when
        boolean waiting = await("다음 백업까지", 20);
        Thread.sleep(3_500);

        // then
        assertThat(waiting).as("상한 뒤에 다음 일정을 기다려야 한다: %s", lines).isTrue();
        assertThat(lines).anyMatch(line -> line.contains("시간 상한"));
        // 남으면 백업처럼 보이지 않으면서 디스크만 쓴다.
        assertThat(Files.exists(temp.resolve("backups/.gyeongjung-test.partial"))).isFalse();
        // 동시에 도는 배포 직전 백업이 쓰고 있는 파일을 지우면 그 배포가 멈춘다.
        assertThat(temp.resolve("backups/.gyeongjung-deploying.partial")).exists();
        // 백업이 띄운 자식(mysqldump 같은)까지 함께 끝나야 한다. 남으면 다음 백업과 겹친다.
        assertThat(Files.exists(temp.resolve("child-survived"))).isFalse();
    }

    @Test
    void 상한_안에_끝나는_백업은_중단_메시지_없이_다음_일정을_기다린다() throws Exception {
        // given
        start(Map.of("FAKE_MODE", "ok", "BACKUP_TIMEOUT_SECONDS", "5"));

        // when
        boolean waiting = await("다음 백업까지", 20);

        // then
        assertThat(waiting).as("%s", lines).isTrue();
        assertThat(lines).noneMatch(line -> line.contains("시간 상한"));
    }

    // 강제로 끝난 직후에는 파일이 새것이라 지우지 못한다. 그 뒤 백업이 계속 성공해도 치워야 디스크에 남지 않는다.
    @Test
    void 성공한_백업_뒤에도_오래된_임시_파일을_치운다() throws Exception {
        // given
        start(Map.of("FAKE_MODE", "leftover", "BACKUP_TIMEOUT_SECONDS", "5"));

        // when
        boolean waiting = await("다음 백업까지", 20);

        // then
        assertThat(waiting).as("%s", lines).isTrue();
        assertThat(temp.resolve("backups/.gyeongjung-test.partial")).doesNotExist();
    }

    @Test
    void 실패한_백업은_기존대로_다음_일정에_다시_시도하고_상한_메시지는_없다() throws Exception {
        // given
        start(Map.of("FAKE_MODE", "fail", "BACKUP_TIMEOUT_SECONDS", "5"));

        // when
        boolean waiting = await("다음 백업까지", 20);

        // then
        assertThat(waiting).as("%s", lines).isTrue();
        assertThat(lines).anyMatch(line -> line.contains("백업이 실패했다"));
        assertThat(lines).noneMatch(line -> line.contains("시간 상한"));
    }

    @Test
    void TERM을_무시하는_백업도_강제로_끝내고_다음_일정을_기다린다() throws Exception {
        // given
        start(
                Map.of(
                        "FAKE_MODE", "ignore-term",
                        "BACKUP_TIMEOUT_SECONDS", "1",
                        "BACKUP_KILL_AFTER_SECONDS", "1"));

        // when
        // 기본 강제 종료 대기(10초)보다 짧게 기다린다. 환경변수(1초)를 읽어야만 이 안에 끝난다.
        boolean waiting = await("다음 백업까지", 7);

        // then
        assertThat(waiting).as("강제 종료 뒤에 다음 일정을 기다려야 한다: %s", lines).isTrue();
        assertThat(lines).anyMatch(line -> line.contains("시간 상한"));
    }

    @Test
    void 시간_상한이_양의_정수가_아니면_시작하지_않고_2로_끝난다() throws Exception {
        for (String invalid : List.of("abc", "0", "-5", "")) {
            // when
            start(Map.of("BACKUP_TIMEOUT_SECONDS", invalid));
            boolean exited = loop.waitFor(10, TimeUnit.SECONDS);

            // then
            assertThat(exited).as("%s", invalid).isTrue();
            assertThat(loop.exitValue()).as("%s: %s", invalid, lines).isEqualTo(2);
            assertThat(Files.exists(temp.resolve("starts.log"))).as("백업을 시작하지 않는다").isFalse();
            lines.clear();
        }
    }

    private void start(Map<String, String> env) throws IOException {
        Path script = write("backup.sh", FAKE_BACKUP);
        ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                RepositoryFiles.root()
                                        .resolve("ops/backup/backup-loop.sh")
                                        .toString())
                        .redirectErrorStream(true);
        builder.environment().put("BACKUP_COMMAND", script.toString());
        builder.environment()
                .put("BACKUP_DIR", Files.createDirectories(temp.resolve("backups")).toString());
        builder.environment().put("FAKE_STATE", temp.toString());
        builder.environment().putAll(env);
        ensureTimeoutCommand(builder);
        loop = builder.start();
        Thread reader =
                new Thread(() -> {
                    try (BufferedReader in =
                            new BufferedReader(
                                    new InputStreamReader(
                                            loop.getInputStream(), StandardCharsets.UTF_8))) {
                        in.lines().forEach(lines::add);
                    } catch (IOException ignored) {
                        // 프로세스가 끝나면 스트림이 닫힌다
                    }
                });
        reader.setDaemon(true);
        reader.start();
    }

    private void ensureTimeoutCommand(ProcessBuilder builder) throws IOException {
        boolean found =
                java.util.Arrays.stream(System.getenv("PATH").split(":"))
                        .anyMatch(dir -> Files.isExecutable(Path.of(dir, "timeout")));
        if (!found) {
            Path bin = Files.createDirectories(temp.resolve("shim-bin"));
            Files.writeString(bin.resolve("timeout"), TIMEOUT_SHIM);
            Files.setPosixFilePermissions(
                    bin.resolve("timeout"), PosixFilePermissions.fromString("rwxr-xr-x"));
            builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        }
    }

    private Path write(String name, String content) throws IOException {
        Path file = Files.writeString(temp.resolve(name), content);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    private boolean await(String fragment, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (lines.stream().anyMatch(line -> line.contains(fragment))) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }
}
