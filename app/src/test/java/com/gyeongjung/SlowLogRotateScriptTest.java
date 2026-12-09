package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

// MySQL이 쓰는 슬로우 로그 파일의 회전만 본다. 진짜 MySQL이 파일에 쓰는 것은 SlowQueryLogIT가 본다.
class SlowLogRotateScriptTest {

    private static final Path SCRIPT =
            RepositoryFiles.root().resolve("ops/mysql/slowlog-rotate.sh");

    @TempDir Path temp;

    private Path dir;
    private Process loop;
    private final List<String> output = new CopyOnWriteArrayList<>();

    private record Result(int exitCode, String output) {}

    @AfterEach
    void stopLoop() {
        if (loop != null) {
            loop.destroyForcibly();
        }
    }

    @Test
    void 크기를_넘으면_보관본으로_복사하고_원본은_비운다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        String content = big("first");
        Files.writeString(dir.resolve("slow.log"), content);

        // when
        Result result = once(Map.of());

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(Files.size(dir.resolve("slow.log"))).isZero();
        assertThat(Files.readString(dir.resolve("slow.log.1"))).isEqualTo(content);
        assertThat(result.output()).contains("회전");
    }

    @Test
    void 크기_안이면_건드리지_않는다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), "small\n");

        // when
        Result result = once(Map.of());

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(Files.readString(dir.resolve("slow.log"))).isEqualTo("small\n");
        assertThat(dir.resolve("slow.log.1")).doesNotExist();
    }

    @Test
    void 보관_개수를_넘는_옛_보관본은_지우고_나머지는_한_칸씩_민다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), big("newest"));
        Files.writeString(dir.resolve("slow.log.1"), "A");
        Files.writeString(dir.resolve("slow.log.2"), "B");
        Files.writeString(dir.resolve("slow.log.3"), "C");

        // when
        Result result = once(Map.of("SLOWLOG_KEEP", "2"));

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(Files.readString(dir.resolve("slow.log.1"))).startsWith("newest");
        assertThat(Files.readString(dir.resolve("slow.log.2"))).isEqualTo("A");
        assertThat(dir.resolve("slow.log.3")).doesNotExist();
    }

    @Test
    void 기간이_지난_보관본만_지우고_지금_쓰는_파일은_지우지_않는다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), "live\n");
        Files.writeString(dir.resolve("slow.log.1"), "recent");
        Files.writeString(dir.resolve("slow.log.2"), "old");
        setAge(dir.resolve("slow.log"), 30);
        setAge(dir.resolve("slow.log.1"), 1);
        setAge(dir.resolve("slow.log.2"), 15);

        // when
        Result result = once(Map.of("SLOWLOG_MAX_AGE_DAYS", "14"));

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(dir.resolve("slow.log.2")).doesNotExist();
        assertThat(dir.resolve("slow.log.1")).exists();
        assertThat(dir.resolve("slow.log")).exists();
    }

    @Test
    void 파일이_아직_없으면_조용히_넘어간다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));

        // when
        Result result = once(Map.of());

        // then
        assertThat(result.exitCode()).as(result.output()).isZero();
        try (var files = Files.list(dir)) {
            assertThat(files.toList()).isEmpty();
        }
    }

    @Test
    void 복사에_실패하면_원본을_비우지_않는다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        String content = big("keep-me");
        Files.writeString(dir.resolve("slow.log"), content);
        String path = pathWithFailing("cp");

        // when
        Result result = once(Map.of("PATH", path));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("slow.log"))).isEqualTo(content);
        assertThat(result.output()).contains("비우지 않았다");
    }

    @Test
    void 보관본을_옮기다_실패하면_원본을_비우지_않고_옛_보관본도_지키고_실패를_알린다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        String content = big("keep-me");
        Files.writeString(dir.resolve("slow.log"), content);
        Files.writeString(dir.resolve("slow.log.1"), "OLD");

        // when
        // .1을 .2로 미는 이동만 실패하게 한다. 다른 이동까지 실패하면 마지막 이동의 실패가 이 실패를 가려서 밀기의 확인이 빠져도 통과한다.
        Result result =
                once(
                        Map.of(
                                "PATH",
                                pathWithShim(
                                        "mv",
                                        "case \"$2\" in *.2) exit 1 ;; esac\nexec /bin/mv \"$@\"")));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("slow.log"))).isEqualTo(content);
        assertThat(Files.readString(dir.resolve("slow.log.1"))).isEqualTo("OLD");
        assertThat(result.output()).contains("비우지 않았다");
        assertThat(dir.resolve("slow.log.new")).doesNotExist();
    }

    @Test
    void 새_보관본으로_바꾸다_실패해도_원본을_비우지_않는다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        String content = big("keep-me");
        Files.writeString(dir.resolve("slow.log"), content);

        // when
        Result result = once(Map.of("PATH", pathWithFailing("mv")));

        // then
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(Files.readString(dir.resolve("slow.log"))).isEqualTo(content);
        assertThat(dir.resolve("slow.log.new")).doesNotExist();
    }

    @ParameterizedTest(name = "{0}={1}")
    @MethodSource("invalidSettings")
    void 숫자가_아니거나_0_이하인_설정이면_시작하지_않고_2로_끝난다(String name, String value) throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), big("untouched"));

        // when
        Result result = once(Map.of(name, value));

        // then
        assertThat(result.exitCode()).as(result.output()).isEqualTo(2);
        assertThat(result.output()).contains(name);
        assertThat(dir.resolve("slow.log.1")).doesNotExist();
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                        "SLOWLOG_MAX_MB",
                        "SLOWLOG_KEEP",
                        "SLOWLOG_MAX_AGE_DAYS",
                        "SLOWLOG_CHECK_SECONDS")
                .flatMap(name ->
                        Stream.of("abc", "0", "-5", "").map(value -> Arguments.of(name, value)));
    }

    @Test
    void 시작하자마자_한_번_확인한다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), big("first"));

        // when
        startLoop(Map.of("SLOWLOG_CHECK_SECONDS", "300"));

        // then
        assertThat(await(() -> exists("slow.log.1"), 5)).as("300초 주기를 기다리지 않고 회전").isTrue();
    }

    @Test
    void 주기마다_다시_확인한다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        Files.writeString(dir.resolve("slow.log"), "small\n");

        // when
        startLoop(Map.of("SLOWLOG_CHECK_SECONDS", "1"));
        replaceLog(big("first"));

        // then
        // 보관본 파일이 보이는 것은 비우기가 끝났다는 뜻이 아니다. 회전이 끝난 뒤 남기는 로그를 기다린 다음에 파일을 바꾸고 읽는다.
        assertThat(await(() -> rotations() >= 1, 10)).as("첫 회전").isTrue();
        replaceLog(big("second"));
        assertThat(await(() -> rotations() >= 2, 10)).as("다음 주기에 또 회전").isTrue();
        assertThat(Files.readString(dir.resolve("slow.log.1"))).startsWith("second");
        assertThat(Files.readString(dir.resolve("slow.log.2"))).startsWith("first");
    }

    @Test
    void 종료_신호를_받으면_다음_확인을_기다리지_않고_바로_끝난다() throws Exception {
        // given
        dir = Files.createDirectory(temp.resolve("slowlog"));
        startLoop(Map.of("SLOWLOG_CHECK_SECONDS", "300"));
        Thread.sleep(1000);

        // when
        long start = System.nanoTime();
        // Process.destroy()는 출력 파이프도 닫아서 종료 로그를 쓰던 스크립트가 SIGPIPE(141)로 끝난다. docker stop처럼 신호만 보낸다.
        new ProcessBuilder("kill", "-TERM", String.valueOf(loop.pid())).start().waitFor();
        boolean exited = loop.waitFor(5, TimeUnit.SECONDS);

        // then
        assertThat(exited).as("TERM 뒤 5초 안에 끝남").isTrue();
        assertThat(loop.exitValue()).isZero();
        assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).isLessThan(5);
    }

    private Result once(Map<String, String> overrides) throws IOException, InterruptedException {
        Process process = builder("--once", overrides).start();
        String output = new String(process.getInputStream().readAllBytes());
        return new Result(process.waitFor(), output);
    }

    private void startLoop(Map<String, String> overrides) throws IOException {
        loop = builder(null, overrides).start();
        Process started = loop;
        Thread reader =
                new Thread(() -> {
                    try (BufferedReader lines =
                            new BufferedReader(
                                    new InputStreamReader(
                                            started.getInputStream(), StandardCharsets.UTF_8))) {
                        lines.lines().forEach(output::add);
                    } catch (IOException ignored) {
                        // 시험이 끝나 프로세스를 끊으면 읽기도 끝난다.
                    }
                });
        reader.setDaemon(true);
        reader.start();
    }

    private long rotations() {
        return output.stream().filter(line -> line.contains("회전했다")).count();
    }

    private String pathWithFailing(String command) throws IOException {
        return pathWithShim(command, "exit 1");
    }

    private String pathWithShim(String command, String body) throws IOException {
        Path shim = Files.createDirectories(temp.resolve("shim"));
        Path script = shim.resolve(command);
        Files.writeString(script, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return shim + ":" + System.getenv("PATH");
    }

    private ProcessBuilder builder(String argument, Map<String, String> overrides) {
        List<String> command =
                argument == null
                        ? List.of("bash", SCRIPT.toString())
                        : List.of("bash", SCRIPT.toString(), argument);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> env = new HashMap<>();
        // 시험 파일이 작아도 회전하도록 기준을 1MB로 둔다.
        env.put("SLOWLOG_MAX_MB", "1");
        env.put("SLOWLOG_DIR", dir.toString());
        env.putAll(overrides);
        builder.environment().putAll(env);
        return builder;
    }

    // 쓰는 도중의 반쪽 파일을 스크립트가 읽지 않도록, 임시 파일을 쓰고 한 번에 바꿔 놓는다.
    private void replaceLog(String content) throws IOException {
        Path staged = dir.resolve(".staged");
        Files.writeString(staged, content);
        Files.move(staged, dir.resolve("slow.log"), StandardCopyOption.ATOMIC_MOVE);
    }

    private static String big(String marker) {
        return marker + "\n" + "x".repeat(1_200_000);
    }

    private static void setAge(Path file, int days) throws IOException {
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(days, ChronoUnit.DAYS)));
    }

    private boolean exists(String name) {
        return Files.exists(dir.resolve(name));
    }

    private static boolean await(BooleanSupplier condition, int seconds)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }
}
