package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

// compose의 mysql 서비스와 같은 이미지와 시작 인자로 진짜 MySQL을 띄워서, 설정이 슬로우 로그를 실제로 남기는지 본다(#72).
// 플래그가 빠지거나 철자가 틀리면 MySQL은 오류 없이 슬로우 로그만 안 남기므로 이 시험이 아니면 알 수 없다.
class SlowQueryLogIT {

    private static final String LOG_FLAG = "--slow-query-log-file=";

    @Test
    @Timeout(180)
    void 기준을_넘은_쿼리만_슬로우_로그에_남는다() throws Exception {
        // given
        Map<String, Object> mysql = ComposeServices.service("mysql");
        List<String> flags =
                ComposeServices.strings(mysql, "command").stream()
                        .map(ComposeServices::withDefaults)
                        .toList();
        String logPath =
                flags.stream()
                        .filter(flag -> flag.startsWith(LOG_FLAG))
                        .map(flag -> flag.substring(LOG_FLAG.length()))
                        .findFirst()
                        .orElse("(슬로우 로그 파일 인자 없음)");

        // 공유 MySQL 컨테이너(MySqlContainerSupport)는 시작 인자를 바꿀 수 없어서, compose와 같은 인자로 따로 띄운다.
        try (GenericContainer<?> container =
                new GenericContainer<>(DockerImageName.parse((String) mysql.get("image")))
                        .withEnv("MYSQL_ROOT_PASSWORD", "test")
                        .withCommand(flags.toArray(String[]::new))
                        // 이미지는 초기화용 임시 서버(port: 0)와 진짜 서버(port: 3306)가 차례로 "ready for connections"를
                        // 낸다.
                        .waitingFor(
                                Wait.forLogMessage(".*ready for connections.*port: 3306.*", 1)
                                        .withStartupTimeout(Duration.ofSeconds(120)))) {
            container.start();

            // when
            sql(container, "SELECT SLEEP(1.3)");
            sql(container, "SELECT 42424242");
            String log = container.execInContainer("cat", logPath).getStdout();

            // then
            assertThat(log).contains("Query_time").contains("SELECT SLEEP(1.3)");
            assertThat(log).doesNotContain("42424242");
        }
    }

    private static void sql(GenericContainer<?> container, String statement) throws Exception {
        container.execInContainer("mysql", "-uroot", "-ptest", "-N", "-e", statement);
    }
}
