package com.gyeongjung;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.persistence.EntityManager;
import jakarta.persistence.QueryTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 기본값(30초)을 기다릴 수 없어서 환경변수 자리에 2초를 준다. 풀은 2개로 줄여서, 끊긴 연결이 풀에 돌아오지 않고 새면 세 번째
// 쿼리가 풀 대기에서 막히게 한다.
@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            "DB_QUERY_TIMEOUT_MS=2000",
            "spring.datasource.hikari.maximum-pool-size=2"
        })
@Timeout(60)
class DbQueryTimeoutIT extends AbstractMySqlIT {

    // 타임아웃(2초)보다 오래 걸리지만 스스로 끝나는 쿼리다. 타임아웃이 없을 때 시험이 끝없이 도는 것을 막는다.
    private static final String SLOW_QUERY = "SELECT SLEEP(6)";

    @Autowired EntityManager entityManager;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbcTemplate;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @AfterEach
    void stopExecutor() {
        executor.shutdownNow();
    }

    @Test
    void JdbcTemplate_쿼리도_정한_시간에_끊긴다() {
        // when
        long start = System.nanoTime();
        Throwable thrown =
                catchThrowable(() -> jdbcTemplate.queryForObject(SLOW_QUERY, Integer.class));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        // then
        // 수집 저장(JdbcPositionEventStore)은 JdbcTemplate를 써서 JPA 쿼리 타임아웃이 걸리지 않는다.
        assertThat(thrown).isInstanceOf(DataAccessException.class);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void 오래_걸리는_쿼리는_정한_시간에_끊기고_연결이_풀에_돌아온다() throws Exception {
        // given
        HikariPoolMXBean pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();

        // when
        List<Duration> failedAfter = new ArrayList<>();
        for (int attempt = 0; attempt < 3; attempt++) {
            failedAfter.add(timeToFailure());
        }

        // then
        assertThat(failedAfter)
                .allSatisfy(elapsed ->
                        assertThat(elapsed)
                                .isBetween(Duration.ofMillis(1_500), Duration.ofSeconds(6)));
        assertThat(pool.getActiveConnections()).isZero();
        assertThat(selectOne()).isEqualTo(1);
    }

    private Duration timeToFailure() throws Exception {
        Future<Duration> attempt = executor.submit(this::runSlowQuery);
        return attempt.get(15, TimeUnit.SECONDS);
    }

    private Duration runSlowQuery() {
        long start = System.nanoTime();
        Throwable thrown =
                catchThrowable(() ->
                        new TransactionTemplate(transactions)
                                .execute(status ->
                                        entityManager
                                                .createNativeQuery(SLOW_QUERY)
                                                .getSingleResult()));
        assertThat(thrown).isInstanceOf(QueryTimeoutException.class);
        return Duration.ofNanos(System.nanoTime() - start);
    }

    private int selectOne() {
        return ((Number) entityManager.createNativeQuery("SELECT 1").getSingleResult()).intValue();
    }
}
