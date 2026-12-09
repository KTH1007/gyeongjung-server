package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

// 운영 문서(#40)가 비어 가지 않게 지킨다. 시크릿 교체 절차는 시크릿이 늘 때 같이 늘어야 하고, 월 점검 항목은 실수로 지워지면 안 된다.
class OpsDocsTest {

    // 이름으로 시크릿을 가려낸다. 새 시크릿 변수를 .env.example에 추가하면 교체 절차가 문서에 없을 때 실패한다.
    private static final Pattern SECRET_NAME =
            Pattern.compile("(PASSWORD|SECRET|TOKEN|WEBHOOK|ACCESS_KEY|CREDENTIALS)");
    private static final Pattern ENV_VARIABLE = Pattern.compile("^#?\\s*([A-Z][A-Z0-9_]+)=");

    @Test
    void env_example의_모든_시크릿_변수는_시크릿_교체_절에_있다() throws IOException {
        // given
        List<String> secrets = secretVariables();
        String section = section("docs/deploy.md", "## 시크릿 교체");

        // when
        List<String> missing = secrets.stream().filter(name -> !section.contains(name)).toList();

        // then
        // 변수를 하나도 못 찾았으면 아래 비교가 아무것도 보지 않은 것이다.
        assertThat(secrets)
                .contains("DB_PASSWORD", "DISCORD_WEBHOOK_URL", "CLOUDFLARE_CREDENTIALS_FILE");
        assertThat(missing).as("교체 절차가 없는 시크릿").isEmpty();
    }

    @Test
    void 시크릿_교체_절은_새것을_먼저_만들고_확인한_뒤_옛것을_지우는_순서를_말한다() throws IOException {
        // when
        String section = section("docs/deploy.md", "## 시크릿 교체");

        // then
        assertThat(section).contains("새것을 먼저").contains("옛것");
        // 환경변수만 바꾸면 반영되지 않는 것(로컬 확인 2026-12-09)은 그 사실과 교체 방법이 있어야 한다.
        assertThat(section).contains("ALTER USER").contains("reset-admin-password");
    }

    @Test
    void 월_점검에는_디스크_서버_밖_버킷_인증서와_도메인_안_쓰는_리소스_점검이_있다() throws IOException {
        // when
        String monthly = section("docs/runbook.md", "## 정기 점검");

        // then
        assertThat(monthly).contains("df -h /").contains("docker system df");
        assertThat(monthly).contains("30일").contains("익명");
        assertThat(monthly).contains("Universal SSL").contains("deploy-hook");
        assertThat(monthly).contains("스냅샷").contains("고정 IP");
    }

    @Test
    void 비용_관리_절에는_비용표_예산_알림_무료_한도_ghcr_정리_규칙이_있다() throws IOException {
        // when
        String costs = section("docs/deploy.md", "## 비용 관리");

        // then
        assertThat(costs).contains("비용표").contains("예산 알림").contains("무료 한도");
        assertThat(costs).contains("ghcr").contains("크레딧");
    }

    private static List<String> secretVariables() throws IOException {
        List<String> names = new ArrayList<>();
        for (String line : Files.readAllLines(RepositoryFiles.root().resolve(".env.example"))) {
            Matcher matcher = ENV_VARIABLE.matcher(line);
            if (matcher.find() && SECRET_NAME.matcher(matcher.group(1)).find()) {
                names.add(matcher.group(1));
            }
        }
        return names;
    }

    // "## 제목"으로 시작하는 절부터 다음 "## "까지를 돌려준다. 절이 없으면 실패한다.
    @Test
    void 설정_롤백_절은_되돌리고_서버를_갱신하고_배포한_뒤_다시_만들어졌는지_보는_순서를_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 설정 변경이 장애를 냈을 때");

        // then
        int revert = section.indexOf("git revert");
        int pull = section.indexOf("git pull");
        int deploy = section.indexOf("deploy 워크플로");
        int check = section.indexOf("다시 만들어졌는지");
        assertThat(revert).as("되돌리기").isGreaterThanOrEqualTo(0);
        assertThat(pull).as("서버 저장소 갱신은 되돌린 뒤").isGreaterThan(revert);
        assertThat(deploy).as("배포는 서버 갱신 뒤").isGreaterThan(pull);
        assertThat(check).as("확인은 배포 뒤").isGreaterThan(deploy);
    }

    @Test
    void 설정_롤백_절은_이미지_이름에서_태그만_뽑고_손으로_올리면_안_되는_이유를_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 설정 변경이 장애를 냈을 때");

        // then
        // deploy 워크플로의 tag는 커밋 해시만 받는데 docker inspect는 이미지 이름 전체를 낸다.
        assertThat(section).contains("sed 's/.*://'");
        // APP_IMAGE 없이 손으로 올리면 compose가 기본 이름의 이미지를 찾다가 서버에서 빌드를 시도한다.
        assertThat(section).contains("APP_IMAGE");
    }

    @Test
    void 배포_전_nginx_설정_점검은_채택한_방법과_채택하지_않은_방법을_이유와_함께_말한다() throws IOException {
        // when
        String section = section("docs/deploy.md", "### 설정 오류를 배포 전에 막는 방법");

        // then
        // 채택한 방법은 실제로 있는 시험이어야 한다.
        assertThat(section).contains("NginxConfigCheckIT");
        assertThat(
                        RepositoryFiles.root()
                                .resolve(
                                        "app/src/test/java/com/gyeongjung/NginxConfigCheckIT.java"))
                .exists();
        // 사전 점검에 넣지 않은 이유(읽기 전용 약속)와 못 보는 것(서버 .env와 인증서)이 적혀 있어야 한다.
        assertThat(section).contains("읽기 전용").contains(".env").contains("인증서");
    }

    private static String section(String file, String heading) throws IOException {
        String text = Files.readString(RepositoryFiles.root().resolve(file));
        int start = text.indexOf("\n" + heading);
        assertThat(start).as("%s에 '%s' 절이 있어야 한다", file, heading).isGreaterThanOrEqualTo(0);
        int next = text.indexOf("\n## ", start + 1);
        return next < 0 ? text.substring(start) : text.substring(start, next);
    }
}
