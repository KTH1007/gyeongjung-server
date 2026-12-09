package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

// MySQL이 쓰는 슬로우 로그와 그것을 회전시키는 서비스가 같은 볼륨을 보고, 필요한 권한만 갖는지 지킨다(#72).
class SlowLogComposeTest {

    private static final String SCRIPT = "ops/mysql/slowlog-rotate.sh";

    @Test
    void mysql은_슬로우_로그를_전용_볼륨의_파일에_쓴다() throws IOException {
        // given
        Map<String, Object> mysql = ComposeServices.service("mysql");

        // when
        List<String> command = ComposeServices.strings(mysql, "command");
        List<String> volumes = ComposeServices.strings(mysql, "volumes");

        // then
        assertThat(command)
                .contains("--slow-query-log=ON", "--log-output=FILE")
                .contains("--slow-query-log-file=/var/lib/mysql-files/slow.log")
                .contains("--long-query-time=${SLOW_QUERY_SECONDS:-1}");
        // 데이터 폴더(mysql-data)와 따로 둬서 회전 서비스에 DB 파일을 열어 주지 않는다.
        assertThat(volumes).contains("mysql-slowlog:/var/lib/mysql-files");
        assertThat(ComposeServices.root())
                .extractingByKey("volumes")
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsKey("mysql-slowlog");
    }

    @Test
    void 회전_서비스는_같은_볼륨을_mysql_사용자의_최소_권한으로_다룬다() throws IOException {
        // given
        Map<String, Object> rotate = ComposeServices.service("slowlog-rotate");
        Map<String, Object> mysql = ComposeServices.service("mysql");

        // when
        List<String> volumes = ComposeServices.strings(rotate, "volumes");

        // then
        // 새 이미지를 받지 않고 이미 쓰는 mysql 이미지를 쓴다.
        assertThat(rotate.get("image")).isEqualTo(mysql.get("image"));
        assertThat(volumes).contains("mysql-slowlog:/slowlog", "./ops/mysql:/ops/mysql:ro");
        // 로그 파일 소유자(mysql, uid 999)로 실행하면 파일을 비우는 데 특별한 권한이 필요 없다.
        assertThat(rotate.get("user")).isEqualTo("999:999");
        assertThat(ComposeServices.strings(rotate, "cap_drop")).containsExactly("ALL");
        assertThat(ComposeServices.strings(rotate, "entrypoint"))
                .containsExactly("bash", "/ops/mysql/slowlog-rotate.sh");
        // 볼륨을 mysql이 먼저 마운트해야 파일 소유자가 mysql이 된다. 회전 서비스가 먼저 마운트하면 root 소유라 쓰지 못한다.
        assertThat(rotate.get("depends_on"))
                .isEqualTo(Map.of("mysql", Map.of("condition", "service_healthy")));
        assertThat(rotate).containsKey("mem_limit");
        assertThat(rotate.get("restart")).isEqualTo("unless-stopped");
    }

    @Test
    void compose의_회전_기본값은_스크립트의_기본값과_같다() throws IOException {
        // given
        Map<String, Object> rotate = ComposeServices.service("slowlog-rotate");
        String script = Files.readString(RepositoryFiles.root().resolve(SCRIPT));
        @SuppressWarnings("unchecked")
        Map<String, Object> environment = (Map<String, Object>) rotate.get("environment");

        // when
        Pattern scriptDefault =
                Pattern.compile("^(SLOWLOG_[A-Z_]+)=\\$\\{\\1-(\\d+)}$", Pattern.MULTILINE);
        Matcher matcher = scriptDefault.matcher(script);
        int checked = 0;

        // then
        while (matcher.find()) {
            checked++;
            assertThat(
                            ComposeServices.withDefaults(
                                    String.valueOf(environment.get(matcher.group(1)))))
                    .as(matcher.group(1))
                    .isEqualTo(matcher.group(2));
        }
        // 기본값을 하나도 못 찾았으면 위 비교가 아무것도 보지 않은 것이다.
        assertThat(checked).isEqualTo(4);
    }
}
