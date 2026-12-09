package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

// 운영은 서비스 연결(@ServiceConnection) 없이 spring.datasource.url로 DataSource를 만든다. 다른 통합 시험은 모두 서비스 연결을 써서
// 이 경로의 설정 바인딩 오류(#65 배포가 worker 시작 실패로 롤백됨)를 잡지 못했다. 공유 MySQL 컨테이너는 서비스 연결이 붙어 있어서
// 따로 띄운다.
@SpringBootTest
@ContextConfiguration(initializers = ProdLikeDataSourceStartupIT.ComposeEnvironment.class)
class ProdLikeDataSourceStartupIT {

    // compose가 worker 컨테이너에 주는 환경변수를 환경변수 방식 그대로 시험 환경에 넣는다. 이름이 -systemEnvironment로 끝나야 스프링이
    // SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT 같은 이름을
    // spring.datasource.hikari.connection-timeout으로 읽는다. compose에 새
    // 환경변수가 생겨도 시험이 따라가서, 설정 바인딩을 깨는 변수를 CI에서 잡는다.
    static class ComposeEnvironment
            implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        // 접속 정보는 시험 컨테이너의 것을 쓴다.
        private static final Set<String> CONNECTION =
                Set.of("DB_URL", "DB_USERNAME", "DB_PASSWORD");

        @Override
        @SuppressWarnings("unchecked")
        public void initialize(ConfigurableApplicationContext context) {
            try {
                Map<String, Object> environment = new LinkedHashMap<>();
                ((Map<String, Object>) ComposeServices.service("worker").get("environment"))
                        .forEach((name, value) -> {
                            if (!CONNECTION.contains(name)) {
                                environment.put(
                                        name, ComposeServices.withDefaults(String.valueOf(value)));
                            }
                        });
                context.getEnvironment()
                        .getPropertySources()
                        .addFirst(
                                new SystemEnvironmentPropertySource(
                                        "compose-systemEnvironment", environment));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private static final GenericContainer<?> MYSQL =
            new GenericContainer<>(DockerImageName.parse("mysql:8.4"))
                    .withEnv("MYSQL_ROOT_PASSWORD", "test")
                    .withEnv("MYSQL_DATABASE", "gyeongjung")
                    .withEnv("MYSQL_USER", "app")
                    .withEnv("MYSQL_PASSWORD", "apppw")
                    .withExposedPorts(3306)
                    // 초기화용 임시 서버(port: 0)가 아니라 진짜 서버(port: 3306)가 뜬 것을 기다린다.
                    .waitingFor(
                            Wait.forLogMessage(".*ready for connections.*port: 3306.*", 1)
                                    .withStartupTimeout(Duration.ofSeconds(120)));

    static {
        MYSQL.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add(
                "spring.datasource.url",
                () ->
                        "jdbc:mysql://"
                                + MYSQL.getHost()
                                + ":"
                                + MYSQL.getMappedPort(3306)
                                + "/gyeongjung");
        registry.add("spring.datasource.username", () -> "app");
        registry.add("spring.datasource.password", () -> "apppw");
        registry.add("logging.file.name", () -> "build/test-logs/gyeongjung.log");
    }

    @Autowired DataSource dataSource;

    @Test
    @Timeout(300)
    void 서비스_연결_없이_URL로만_설정해도_앱이_뜨고_DB에_연결된다() throws SQLException {
        // when
        try (Connection connection = dataSource.getConnection();
                ResultSet result = connection.createStatement().executeQuery("SELECT 1")) {
            // then
            assertThat(result.next()).isTrue();
            assertThat(result.getInt(1)).isEqualTo(1);
        }
    }

    @Test
    @Timeout(300)
    void URL로_설정해도_연결과_소켓_타임아웃이_드라이버에_전달된다() throws SQLException {
        // when
        Properties driver = dataSource.unwrap(HikariDataSource.class).getDataSourceProperties();
        String url = dataSource.unwrap(HikariDataSource.class).getJdbcUrl();

        // then
        // 값은 드라이버 속성이나 URL 어느 쪽으로 가도 되지만 둘 다 없으면 소켓 타임아웃이 없는 것이다(JdbcSocketTimeoutIT).
        String settings = driver + " " + url;
        assertThat(settings)
                .containsIgnoringCase("connectTimeout")
                .containsIgnoringCase("socketTimeout");
    }

    @Test
    @Timeout(300)
    void 풀_크기와_대기_시간은_compose의_환경변수로_정한_값이_그대로_적용된다() throws SQLException {
        // when
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);

        // then
        // compose의 기본값(DB_POOL_MAX_SIZE 5, DB_CONNECTION_TIMEOUT_MS 3000)이 환경변수에서 yml 자리표시자를 거쳐 풀
        // 설정이 된다.
        assertThat(pool.getMaximumPoolSize()).isEqualTo(5);
        assertThat(pool.getConnectionTimeout()).isEqualTo(3000);
    }
}
