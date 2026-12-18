package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
        properties = {
            "logging.file.name=build/test-logs/gyeongjung.log",
            // 쉬는 잠금 연결이 소켓 타임아웃에 끊기지 않는지 짧게 보려고 1초로 줄인다.
            "spring.datasource.hikari.data-source-properties.socketTimeout=1000"
        })
class MySqlCollectorLockIT extends MySqlContainerSupport {

    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbcTemplate;

    private MySqlCollectorLock first;
    private MySqlCollectorLock second;

    @BeforeEach
    void setUp() {
        first = new MySqlCollectorLock(dataSource);
        second = new MySqlCollectorLock(dataSource);
    }

    @AfterEach
    void tearDown() {
        first.release();
        second.release();
    }

    @Test
    void 다른_worker가_쥐고_있으면_얻지_못한다() {
        // given
        assertThat(first.tryAcquire()).isTrue();

        // when
        boolean acquired = second.tryAcquire();

        // then
        assertThat(acquired).isFalse();
    }

    @Test
    void 놓으면_다른_worker가_얻는다() {
        // given
        first.tryAcquire();

        // when
        first.release();

        // then
        assertThat(second.tryAcquire()).isTrue();
    }

    @Test
    void 같은_worker가_여러_번_불러도_한_번_놓으면_풀린다() {
        // given
        first.tryAcquire();
        first.tryAcquire();

        // when
        first.release();

        // then
        assertThat(second.tryAcquire()).isTrue();
    }

    @Test
    void 쥔_연결이_끊기면_다른_worker가_이어받는다() {
        // given
        first.tryAcquire();

        // when
        killHolder();

        // then
        await().atMost(Duration.ofSeconds(5)).until(second::tryAcquire);
    }

    @Test
    void 연결이_끊긴_worker는_다른_worker가_놓을_때까지_얻지_못한다() {
        // given
        first.tryAcquire();
        killHolder();
        await().atMost(Duration.ofSeconds(5)).until(second::tryAcquire);

        // when
        boolean whileOtherHolds = first.tryAcquire();
        second.release();
        boolean afterRelease = first.tryAcquire();

        // then
        assertThat(whileOtherHolds).isFalse();
        assertThat(afterRelease).isTrue();
    }

    @Test
    void 연결이_끊겨도_다음_시도에서_다시_얻는다() {
        // given
        first.tryAcquire();

        // when
        killHolder();

        // then
        await().atMost(Duration.ofSeconds(5)).until(first::tryAcquire);
        assertThat(second.tryAcquire()).isFalse();
    }

    @Test
    void 소켓_타임아웃보다_오래_쉬어도_잠금이_유지된다() throws InterruptedException {
        // given
        first.tryAcquire();

        // when
        Thread.sleep(1_500);

        // then
        assertThat(first.tryAcquire()).isTrue();
        assertThat(second.tryAcquire()).isFalse();
    }

    // 운영에서 연결이 끊기는 상황(네트워크 단절, MySQL 재시작)을 KILL로 흉내 낸다.
    private void killHolder() {
        Long holder =
                jdbcTemplate.queryForObject(
                        "select IS_USED_LOCK('gyeongjung-collector')", Long.class);
        jdbcTemplate.execute("KILL " + holder);
    }
}
