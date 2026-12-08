package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// Authenticated Origin Pulls에 쓰는 CA와 클라이언트 인증서를 만드는 스크립트(ops/tls/make-origin-pull-cert.sh)의 약속을
// 지킨다(#39).
// 키 파일의 권한과 인증서의 용도는 틀리면 보안 문제가 되고, 만든 뒤에는 눈으로 확인하기 어렵다.
class OriginPullCertScriptTest {

    // 이 시험은 확장을 읽으려고 `openssl x509 -ext`를 쓰는데 macOS 기본 LibreSSL에는 그 옵션이 없다(unknown option -ext,
    // 2026-12-07 확인).
    // 스크립트 자체는 LibreSSL 3.3.6에서도 같은 인증서를 만든다. 건너뛰지 않고 실패시키는 것은 시험이 조용히 사라지면 통과로 보이기 때문이다.
    @BeforeEach
    void requireOpenssl3() throws IOException, InterruptedException {
        assertThat(run(List.of("openssl", "version")).output())
                .as("이 시험은 openssl x509 -ext가 있는 OpenSSL 3이 필요하다(macOS는 brew의 openssl@3을 PATH 앞에)")
                .startsWith("OpenSSL 3");
    }

    @Test
    void 만든_폴더와_키_파일은_소유자만_접근한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");

        // when
        ProcessOutput run = script(dir);

        // then
        assertThat(run.exitCode()).as(run.output()).isZero();
        assertThat(mode(dir)).isEqualTo("rwx------");
        assertThat(mode(dir.resolve("ca.key"))).isEqualTo("rw-------");
        assertThat(mode(dir.resolve("client.key"))).isEqualTo("rw-------");
        // 공개 인증서는 다른 계정과 컨테이너도 읽어야 저장소에 올리고 서버에 마운트할 수 있다. 소유자만 읽는 것으로는 부족하다.
        assertThat(mode(dir.resolve("ca.pem"))).isEqualTo("rw-r--r--");
        assertThat(mode(dir.resolve("client.pem"))).isEqualTo("rw-r--r--");
    }

    @Test
    void 클라이언트_인증서는_만든_CA로_검증되고_클라이언트_인증에만_쓸_수_있다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");
        script(dir);

        // when
        ProcessOutput verify =
                run(
                        List.of(
                                "openssl",
                                "verify",
                                "-CAfile",
                                dir.resolve("ca.pem").toString(),
                                "-purpose",
                                "sslclient",
                                dir.resolve("client.pem").toString()));
        String clientExt = ext(dir.resolve("client.pem"));
        String caExt = ext(dir.resolve("ca.pem"));

        // then
        assertThat(verify.exitCode()).as(verify.output()).isZero();
        assertThat(clientExt).contains("TLS Web Client Authentication").contains("CA:FALSE");
        // 서버 인증에는 쓸 수 없다. 서버 인증서로도 통하는 인증서가 새면 원본 서버를 사칭할 수 있다.
        assertThat(clientExt).doesNotContain("TLS Web Server Authentication");
        // pathlen:0은 이 CA가 중간 CA를 다시 발급하지 못하게 한다.
        assertThat(caExt).contains("CA:TRUE").contains("pathlen:0");
    }

    @Test
    void 다른_CA가_만든_인증서는_검증되지_않는다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path first = temp.resolve("a");
        Path second = temp.resolve("b");
        script(first);
        script(second);

        // when
        ProcessOutput same = verifyClient(first.resolve("ca.pem"), first.resolve("client.pem"));
        ProcessOutput other = verifyClient(second.resolve("ca.pem"), first.resolve("client.pem"));

        // then
        // 같은 CA로는 통과해야 한다(대조군). 인증서가 없어서 실패한 것을 "다른 CA라서 거절"로 착각하지 않는다.
        // 실행마다 새 키를 만든다. 고정된 키나 같은 CA가 나오면 어느 환경에서든 같은 인증서가 통과한다.
        assertThat(same.exitCode()).as(same.output()).isZero();
        assertThat(other.exitCode()).isNotZero();
    }

    @Test
    void 클라이언트_인증서의_유효_일수는_인자로_정한다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");

        // when
        script(dir, "30");

        // then
        Path client = dir.resolve("client.pem");
        assertThat(checkend(client, 29)).as("29일 뒤에도 유효").isZero();
        assertThat(checkend(client, 31)).as("31일 뒤에는 만료").isNotZero();
    }

    @Test
    void 비어_있지_않은_폴더에는_만들지_않고_2로_끝난다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = Files.createDirectories(temp.resolve("aop"));
        Path existing = Files.writeString(dir.resolve("ca.key"), "소중한 기존 키");

        // when
        ProcessOutput run = script(dir);

        // then
        // 기존 키를 덮어쓰면 이미 Cloudflare에 올린 인증서와 짝이 어긋난다.
        assertThat(run.exitCode()).isEqualTo(2);
        assertThat(Files.readString(existing)).isEqualTo("소중한 기존 키");
        assertThat(Files.list(dir).count()).isEqualTo(1);
    }

    @Test
    void 읽을_수_없는_폴더에는_만들지_않고_2로_끝난다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = Files.createDirectories(temp.resolve("aop"));
        Path existing = Files.writeString(dir.resolve("ca.key"), "소중한 기존 키");
        // 쓰기와 실행만 되고 읽기는 안 되는 폴더. 목록을 못 읽는 것을 "비어 있다"로 착각하면 기존 키를 덮어쓴다(PR #77 리뷰).
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("-wx------"));
        ProcessOutput run;
        try {
            // when
            run = script(dir);
        } finally {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        }

        // then
        assertThat(run.exitCode()).as(run.output()).isEqualTo(2);
        assertThat(Files.readString(existing)).isEqualTo("소중한 기존 키");
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.count()).isEqualTo(1);
        }
    }

    @Test
    void 출력에는_개인_키_내용이_없고_지문과_만료일이_있다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");

        // when
        ProcessOutput run = script(dir);

        // then
        assertThat(run.output()).doesNotContain("PRIVATE KEY");
        assertThat(run.output()).containsIgnoringCase("sha256").contains("만료");
    }

    @Test
    void 인자가_없거나_일수가_올바른_정수가_아니면_2로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        List<String> invalidDays = List.of("abc", "0", "-1", "1.5", "");
        Map<String, Integer> exitCodes = new LinkedHashMap<>();

        // when
        exitCodes.put("(인자 없음)", run(List.of("bash", scriptPath())).exitCode());
        for (String days : invalidDays) {
            exitCodes.put(
                    "'" + days + "'",
                    script(temp.resolve("aop-" + exitCodes.size()), days).exitCode());
        }

        // then
        // 0일이나 음수 일수로 만들면 만들자마자 만료된 인증서가 나온다. 모든 경우에 종료 코드가 2여야 한다.
        assertThat(exitCodes.values()).containsOnly(2);
        try (Stream<Path> created = Files.list(temp)) {
            assertThat(created.count()).as("잘못된 입력은 아무것도 만들지 않는다").isZero();
        }
    }

    @Test
    void 클라이언트_인증서의_기본_유효_기간은_730일이다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");

        // when
        script(dir);

        // then
        // 2년이다(Cloudflare 문서의 예시와 같다). 만료되면 Cloudflare에서 nginx로 가는 요청이 모두 거절되므로 너무 짧게 잡지 않지만,
        // 길수록 키가 유출됐을 때의 노출 기간이 길어진다. 만료 30일 전과 14일 전에 오는 Cloudflare 알림과 서버 로그의 남은 일수로 놓치지 않는다.
        assertThat(checkend(dir.resolve("client.pem"), 729)).as("729일 뒤에도 유효").isZero();
        assertThat(checkend(dir.resolve("client.pem"), 731)).as("731일 뒤에는 만료").isNotZero();
    }

    @Test
    void CA의_유효_기간이_클라이언트보다_길지_않으면_2로_끝난다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // when
        ProcessOutput equal = script(temp.resolve("same"), "30", "30");
        ProcessOutput shorter = script(temp.resolve("shorter"), "30", "29");

        // then
        // CA가 먼저 만료되면 그 아래 클라이언트 인증서가 아직 유효해도 쓸 수 없다. 같은 날 만료도 허용하지 않는다.
        assertThat(equal.exitCode()).isEqualTo(2);
        assertThat(shorter.exitCode()).isEqualTo(2);
        assertThat(Files.exists(temp.resolve("same"))).isFalse();
        assertThat(Files.exists(temp.resolve("shorter"))).isFalse();
    }

    @Test
    void 이미_있는_빈_폴더는_권한이_느슨해도_소유자만_접근하게_바꾼다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path dir = Files.createDirectories(temp.resolve("aop"));
        Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxr-xr-x"));

        // when
        ProcessOutput run = script(dir);

        // then
        // 사용자가 미리 만들어 둔 폴더에도 개인 키가 들어간다.
        assertThat(run.exitCode()).as(run.output()).isZero();
        assertThat(mode(dir)).isEqualTo("rwx------");
    }

    @Test
    void 만든_폴더에는_네_파일만_남는다(@TempDir Path temp) throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");

        // when
        script(dir);

        // then
        // 서명 요청서, 확장 설정, 일련번호 파일 같은 임시 파일이 남으면 어떤 것이 올릴 파일인지 헷갈린다.
        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.map(path -> path.getFileName().toString()))
                    .containsExactlyInAnyOrder("ca.key", "ca.pem", "client.key", "client.pem");
        }
    }

    @Test
    void 만드는_도중에_실패하면_반쯤_만든_개인_키를_남기지_않는다(@TempDir Path temp)
            throws IOException, InterruptedException {
        // given
        Path dir = temp.resolve("aop");
        // CA까지는 만들고(개인 키 ca.key와 client.key가 이미 있다) 클라이언트 서명 단계(x509 -req)에서 실패하게 한다.
        Path fakeBin = fakeOpenssl(temp, "case \" $* \" in *\" -req \"*) exit 1;; esac");

        // when
        ProcessOutput run = scriptWithFakeOpenssl(dir, fakeBin);

        // then
        assertThat(run.exitCode()).as(run.output()).isNotZero();
        assertThat(Files.exists(dir)).as("실패한 뒤에 개인 키가 든 폴더가 남지 않는다").isFalse();
    }

    // 진짜 openssl 앞에 두는 가짜. 규칙(셸 코드)에 걸리지 않는 호출은 진짜 openssl로 넘긴다.
    private static Path fakeOpenssl(Path temp, String rule)
            throws IOException, InterruptedException {
        Path bin = Files.createDirectories(temp.resolve("bin"));
        String real = run(List.of("sh", "-c", "command -v openssl")).output().trim();
        Path fake =
                Files.writeString(
                        bin.resolve("openssl"),
                        "#!/bin/sh\n" + rule + "\nexec " + real + " \"$@\"\n");
        Files.setPosixFilePermissions(fake, PosixFilePermissions.fromString("rwxr-xr-x"));
        return bin;
    }

    private static ProcessOutput scriptWithFakeOpenssl(Path dir, Path fakeBin)
            throws IOException, InterruptedException {
        ProcessBuilder builder =
                new ProcessBuilder("bash", scriptPath(), dir.toString()).redirectErrorStream(true);
        builder.environment().put("PATH", fakeBin + ":" + System.getenv("PATH"));
        return ProcessOutput.run(builder, 60);
    }

    private static String scriptPath() {
        return RepositoryFiles.root().resolve("ops/tls/make-origin-pull-cert.sh").toString();
    }

    private static ProcessOutput script(Path dir, String... extra)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("bash", scriptPath(), dir.toString()));
        command.addAll(List.of(extra));
        return run(command);
    }

    private static ProcessOutput run(List<String> command)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        ProcessOutput run = ProcessOutput.run(builder, 60);
        assertThat(run.finished()).as("%s가 60초 안에 끝나야 한다", command.get(0)).isTrue();
        return run;
    }

    private static ProcessOutput verifyClient(Path ca, Path client)
            throws IOException, InterruptedException {
        return run(
                List.of(
                        "openssl",
                        "verify",
                        "-CAfile",
                        ca.toString(),
                        "-purpose",
                        "sslclient",
                        client.toString()));
    }

    private static String ext(Path certificate) throws IOException, InterruptedException {
        return run(List.of(
                        "openssl",
                        "x509",
                        "-in",
                        certificate.toString(),
                        "-noout",
                        "-ext",
                        "basicConstraints,extendedKeyUsage"))
                .output();
    }

    private static int checkend(Path certificate, int days)
            throws IOException, InterruptedException {
        return run(List.of(
                        "openssl",
                        "x509",
                        "-in",
                        certificate.toString(),
                        "-noout",
                        "-checkend",
                        String.valueOf(days * 86400L)))
                .exitCode();
    }

    private static String mode(Path path) throws IOException {
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
        return PosixFilePermissions.toString(permissions);
    }
}
