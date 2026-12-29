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
            Pattern.compile("(PASSWORD|SECRET|TOKEN|WEBHOOK|KEY|CREDENTIALS)");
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
                .contains(
                        "DB_PASSWORD",
                        "DISCORD_WEBHOOK_URL",
                        "CLOUDFLARE_CREDENTIALS_FILE",
                        "SEOUL_KEY",
                        "HOLIDAY_KEY",
                        "KRIC_KEY");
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
    void 설정_롤백_절은_되돌리고_배포한_뒤_다시_만들어졌는지_보는_순서를_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 설정 변경이 장애를 냈을 때");

        // then
        int revert = section.indexOf("git revert");
        int deploy = section.indexOf("deploy 워크플로");
        int check = section.indexOf("다시 만들어졌는지");
        assertThat(revert).as("되돌리기").isGreaterThanOrEqualTo(0);
        assertThat(deploy).as("배포는 되돌린 뒤").isGreaterThan(revert);
        assertThat(check).as("확인은 배포 뒤").isGreaterThan(deploy);
        // 배포가 서버 파일을 tag의 커밋으로 맞추므로(#61) 지금 도는 커밋으로 배포하면 잘못된 설정이 그대로 남는다.
        assertThat(section).contains("`tag`에 지금 도는 커밋을 넣지 않는다");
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
    void 알림_대응은_worker와_backup을_손으로_up_d_하지_않고_기존_컨테이너를_start로_켜라고_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 알림별 대응");

        // then
        // APP_IMAGE 없이 up -d 하면 compose가 서버에서 이미지를 빌드해 컨테이너를 바꾼다(로컬에서 확인).
        assertThat(section)
                .doesNotContain("죽었으면 `docker compose up -d <서비스>`")
                .doesNotContain("죽었으면 `docker compose up -d backup`")
                .contains("docker compose start");
    }

    @Test
    void 시크릿_교체는_worker와_backup을_이미지를_지정하지_않고_손으로_up_d_하지_않는다() throws IOException {
        // when
        String section = section("docs/deploy.md", "## 시크릿 교체");

        // then
        // APP_IMAGE, BACKUP_IMAGE 없이 up -d 하면 서버에서 빌드하거나 No such image로 멈춘다(로컬에서 확인).
        assertThat(section)
                .doesNotContain("up -d mysql worker backup`")
                .doesNotContain("up -d grafana backup certbot-renew`")
                .doesNotContain("up -d backup`")
                .contains("--no-build");
    }

    @Test
    void env_값을_넣는_명령은_작은따옴표로_감싸_달러를_그대로_둔다() throws IOException {
        // when
        String section = section("docs/deploy.md", "## 시크릿 교체");

        // then
        // 따옴표가 없으면 compose가 값의 $를 변수로 바꿔 Alpha$X가 Alpha로 잘린다(로컬에서 확인).
        assertThat(section).contains("='%s'").doesNotContain("printf '<이름>=%s");
    }

    @Test
    void env_값_확인은_빈_따옴표를_값으로_세지_않고_빈_입력은_덧붙이지_않는다() throws IOException {
        // when
        String section = section("docs/deploy.md", "## 시크릿 교체");

        // then
        // 작은따옴표로 감싸면 빈 값도 '' 두 글자라서 ^이름=. 로는 빈 값을 못 가린다(로컬에서 확인).
        assertThat(section)
                .contains("grep -c \"^<이름>='..*'\"")
                .contains("[ -n \"$V\" ]")
                .doesNotContain("grep -c '^<이름>=.'");
    }

    @Test
    void 이미지를_구하는_명령은_정지한_컨테이너도_찾는다() throws IOException {
        // when
        String deploy = Files.readString(RepositoryFiles.root().resolve("docs/deploy.md"));
        String runbook = Files.readString(RepositoryFiles.root().resolve("docs/runbook.md"));

        // then
        // ps -q는 실행 중인 컨테이너만 돌려줘서, 멈춘 worker나 backup이면 이미지가 빈 값이 된다(로컬에서 확인).
        assertThat(deploy + runbook)
                .doesNotContain("ps -q worker")
                .doesNotContain("ps -q backup")
                .contains("ps -a -q worker");
    }

    @Test
    void backup_컨테이너가_없으면_deploy_워크플로가_아니라_worker_태그로_다시_만든다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 알림별 대응");

        // then
        // 배포 직전 백업이 backup 컨테이너 안에서 돌아서, backup이 없으면 배포가 종료 코드 10으로 멈춘다(ops/deploy.sh).
        assertThat(section).contains("gyeongjung-backup:").contains("up -d --no-build backup");
    }

    @Test
    void 배포_실패_절은_서울_키가_비어_기동에_실패했을_때를_말한다() throws IOException {
        // when
        String section = subsection("docs/runbook.md", "### 종료 코드 20의 원인 찾기");

        // then
        // 실제 기동 실패 문구에 나오는 속성 이름으로 찾게 한다(이유 문구는 언어 설정에 따라 다르다).
        assertThat(section).contains("seoul.api.key").contains("SEOUL_KEY");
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

    @Test
    void 슬로우_로그_절은_읽는_법과_기준의_한계와_기준을_바꾸는_방법을_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 느린 쿼리와 느린 요청 찾기");

        // then
        assertThat(section).contains("/var/lib/mysql-files/slow.log").contains("tail");
        // 기준 1초는 측정 전 시작값이라는 것과, api의 쿼리 타임아웃(#65)과의 관계가 있어야 한다.
        assertThat(section).contains("SLOW_QUERY_SECONDS").contains("측정 전");
        assertThat(section).contains("DB_QUERY_TIMEOUT_MS");
        // 앱 계정으로는 SET GLOBAL이 안 되므로 .env를 바꿔 다시 만든다는 것(로컬에서 ERROR 1227 확인)이 있어야 한다.
        assertThat(section).contains("SYSTEM_VARIABLES_ADMIN");
        assertThat(section).contains("SLOWLOG_MAX_MB").contains("urt");
        // 0초로 잠깐 켠 뒤 .env에서 지우기만 하면 실행 중인 mysql은 0초를 계속 쓴다. 지운 뒤에도 다시 만들어야 한다.
        assertThat(section).contains("지우기만 하면");
        // 돌고 있는 회전 서비스에 수동 회전을 겹치면 같은 파일을 동시에 바꾼다. 서비스를 다시 시작해서 한 번 확인하게 한다.
        assertThat(section)
                .contains("restart slowlog-rotate")
                .doesNotContain("exec -T slowlog-rotate");
    }

    @Test
    void 슬로우_로그_용량은_보장된_상한이_아니라고_문서와_예시가_말한다() throws IOException {
        // given
        String runbook = section("docs/runbook.md", "## 느린 쿼리와 느린 요청 찾기");
        String deploy = section("docs/deploy.md", "## 메모리와 디스크 예산");
        String example = Files.readString(RepositoryFiles.root().resolve(".env.example"));
        String exampleComment =
                example.substring(
                        example.indexOf("# MySQL 슬로우 로그(#72)"),
                        example.indexOf("# SLOW_QUERY_SECONDS"));

        // then
        // 회전은 확인 주기마다 하므로 그 사이에 기준을 넘어 자란 파일 전체를 복사한다. 60MB는 목표이지 보장이 아니다.
        assertThat(runbook).contains("보장된 상한은 아니");
        assertThat(deploy).contains("보장된 상한은 아님");
        assertThat(exampleComment).contains("보장");
    }

    @Test
    void disk_low_절의_한도_문장에_슬로우_로그가_있다() throws IOException {
        // when
        String section = subsection("docs/runbook.md", "### 디스크 여유 15% 미만");

        // then
        // 이 절은 "로그와 백업은 이미 한도가 있다"고 말한다. 한도가 없는 로그를 만들면 그 문장이 거짓이 된다.
        assertThat(section).contains("한도가 있다").contains("슬로우 로그");
    }

    @Test
    void compose가_읽는_슬로우_로그_변수는_env_example에_있다() throws IOException {
        // given
        String compose = Files.readString(RepositoryFiles.root().resolve("docker-compose.yml"));
        String example = Files.readString(RepositoryFiles.root().resolve(".env.example"));

        // when
        List<String> names =
                Pattern.compile("\\$\\{(SLOW[A-Z_]*):-")
                        .matcher(compose)
                        .results()
                        .map(match -> match.group(1))
                        .distinct()
                        .toList();

        // then
        // 변수를 하나도 못 찾았으면 아래 비교가 아무것도 보지 않은 것이다.
        assertThat(names)
                .contains(
                        "SLOW_QUERY_SECONDS",
                        "SLOWLOG_MAX_MB",
                        "SLOWLOG_KEEP",
                        "SLOWLOG_MAX_AGE_DAYS",
                        "SLOWLOG_CHECK_SECONDS");
        assertThat(names.stream().filter(name -> !example.contains(name)).toList()).isEmpty();
    }

    // ### 절은 다음 ###이나 ##에서 끝난다.
    private static String subsection(String file, String heading) throws IOException {
        String text = Files.readString(RepositoryFiles.root().resolve(file));
        int start = text.indexOf("\n" + heading);
        assertThat(start).as("%s에 '%s' 절이 있어야 한다", file, heading).isGreaterThanOrEqualTo(0);
        int nextSub = text.indexOf("\n### ", start + 1);
        int nextSection = text.indexOf("\n## ", start + 1);
        int end =
                Math.min(
                        nextSub < 0 ? text.length() : nextSub,
                        nextSection < 0 ? text.length() : nextSection);
        return text.substring(start, end);
    }

    @Test
    void 배포_실패_절은_롤백으로_사라진_컨테이너_대신_볼륨의_앱_로그를_보라고_말한다() throws IOException {
        // when
        String section = section("docs/runbook.md", "## 배포 실패 대응");

        // then
        // 종료 코드 20은 새 worker를 이전 이미지로 교체한 뒤라 `logs worker`에는 실패한 새 컨테이너의 로그가 없다. 앱 로그는 볼륨 파일에 남는다.
        assertThat(section)
                .contains("/var/log/gyeongjung/gyeongjung.log")
                .contains("APPLICATION FAILED");
        // 앱 로그는 날짜나 50MB로 .gz로 회전해서 실패 시각의 로그가 보관본에 있을 수 있다.
        assertThat(section).contains("zgrep");
        // 종료 코드 20은 worker가 시작했어도 스모크의 한 검사가 실패하면 나므로 그 경우의 진단 경로가 있어야 한다.
        assertThat(section).contains("스모크").contains("FAIL");
    }

    @Test
    void 배포_실패_절의_표는_셀_안에_이스케이프하지_않은_파이프가_없다() throws IOException {
        // given
        List<String> rows =
                section("docs/runbook.md", "## 배포 실패 대응")
                        .lines()
                        .filter(line -> line.startsWith("|"))
                        .toList();
        Pattern unescaped = Pattern.compile("(?<!\\\\)\\|");

        // when
        long header = unescaped.matcher(rows.get(0)).results().count();
        List<String> broken =
                rows.stream()
                        .filter(row -> unescaped.matcher(row).results().count() != header)
                        .map(row -> row.substring(0, Math.min(row.length(), 40)))
                        .toList();

        // then
        // 셀 안의 파이프(명령의 |, 정규식의 |)는 GitHub 렌더링에서 셀을 끊어 뒤의 안내가 사라진다. 명령은 표 밖에 둔다.
        assertThat(rows).isNotEmpty();
        assertThat(broken).as("열 수가 머리글과 다른 행").isEmpty();
    }

    @Test
    void 이미지_취약점_스캔_절은_정책과_이미지_크기_비용과_스캔이_막을_때의_대응을_말한다() throws IOException {
        // when
        String section = subsection("docs/deploy.md", "### 이미지 취약점 스캔");

        // then
        assertThat(section).contains("Trivy").contains("apt-get upgrade");
        // 업그레이드는 새 레이어로 쌓여 이미지가 커진다(측정값 603MB에서 704MB). 비용을 숨기지 않는다.
        assertThat(section).contains("100MB");
        // 수정 버전이 없는 취약점은 막지 않는다는 기존 정책과, 스캔이 막을 때 로그를 어디서 보는지가 있어야 한다.
        assertThat(section).contains("ignore-unfixed").contains("이미지 취약점 스캔");
    }

    private static String section(String file, String heading) throws IOException {
        String text = Files.readString(RepositoryFiles.root().resolve(file));
        int start = text.indexOf("\n" + heading);
        assertThat(start).as("%s에 '%s' 절이 있어야 한다", file, heading).isGreaterThanOrEqualTo(0);
        int next = text.indexOf("\n## ", start + 1);
        return next < 0 ? text.substring(start) : text.substring(start, next);
    }
}
