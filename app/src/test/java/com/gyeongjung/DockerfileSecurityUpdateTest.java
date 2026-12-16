package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

// CI의 이미지 취약점 스캔은 수정 버전이 있는 HIGH 이상이 있으면 실패한다. 베이스 이미지의 갱신이 늦으면 모든 빌드가 막히므로(#85, 2026-12-09
// glibc CVE-2026-136270) 최종 이미지가 보안 수정을 직접 받는지 지킨다. 이 단계가 "불필요한 최적화"로 지워지면 같은 일이 반복된다.
class DockerfileSecurityUpdateTest {

    @Test
    void 최종_이미지는_root일_때_보안_수정을_올리고_apt_목록을_남기지_않는다() throws IOException {
        // given
        String dockerfile = Files.readString(RepositoryFiles.root().resolve("Dockerfile"));
        String finalStage = dockerfile.substring(dockerfile.lastIndexOf("\nFROM ") + 1);

        // when
        int upgrade = finalStage.indexOf("apt-get upgrade -y");
        int user = finalStage.indexOf("\nUSER app");

        // then
        assertThat(upgrade).as("최종 단계의 apt-get upgrade").isGreaterThanOrEqualTo(0);
        // USER app 뒤에는 패키지를 올릴 권한이 없다.
        assertThat(user).as("USER app").isGreaterThan(upgrade);
        // 목록을 지우지 않으면 이미지가 그만큼 커진다.
        assertThat(finalStage).contains("rm -rf /var/lib/apt/lists/*");
    }

    // pebble은 베이스 이미지에 들어 있는 Go 실행 파일이라 apt upgrade로 고쳐지지 않는다. 앱은 쓰지 않는다(#97).
    @Test
    void 최종_이미지는_쓰지_않는_pebble을_root일_때_지운다() throws IOException {
        // given
        String dockerfile = Files.readString(RepositoryFiles.root().resolve("Dockerfile"));
        String finalStage = dockerfile.substring(dockerfile.lastIndexOf("\nFROM ") + 1);

        // when
        int remove = finalStage.indexOf("rm -f /usr/bin/pebble");
        int user = finalStage.indexOf("\nUSER app");

        // then
        assertThat(remove).as("최종 단계의 pebble 삭제").isGreaterThanOrEqualTo(0);
        // USER app 뒤에는 /usr/bin의 파일을 지울 권한이 없다.
        assertThat(user).as("USER app").isGreaterThan(remove);
    }
}
