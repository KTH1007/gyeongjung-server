package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.DailyCallBudget;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class DailyCallBudgetIT extends MySqlContainerSupport {

    // KST 2026-11-10 12:00
    private static final Instant NOON = Instant.parse("2026-11-10T03:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2026, 11, 10);

    @Autowired JdbcTemplate jdbcTemplate;

    private JdbcApiCallLedger ledger;
    private DailyCallBudget budget;

    @BeforeEach
    void setUp() {
        ledger = new JdbcApiCallLedger(jdbcTemplate);
        budget = new DailyCallBudget(ledger);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from api_call_ledger");
    }

    @Test
    void 하루_950번까지_허락하고_951번째는_거절한다() {
        // given
        for (int i = 0; i < 950; i++) {
            assertThat(budget.tryAcquire(NOON)).isTrue();
        }

        // when
        boolean over = budget.tryAcquire(NOON);

        // then
        assertThat(over).isFalse();
        // 거절된 시도는 세지 않아야 장부가 실제 호출 수와 같다.
        assertThat(ledger.callsOn(DAY)).isEqualTo(950);
    }

    @Test
    void 다시_만들어도_그날_호출_수가_이어진다() {
        // given
        budget.tryAcquire(NOON);
        budget.tryAcquire(NOON);
        budget.tryAcquire(NOON);

        // when
        // 재시작은 메모리를 잃는 것이라, 장부와 예산을 새로 만들어 흉내 낸다.
        JdbcApiCallLedger restarted = new JdbcApiCallLedger(jdbcTemplate);
        new DailyCallBudget(restarted).tryAcquire(NOON);

        // then
        assertThat(restarted.callsOn(DAY)).isEqualTo(4);
    }

    @Test
    void KST_자정이_지나면_새_날짜로_센다() {
        // when
        budget.tryAcquire(Instant.parse("2026-11-10T14:59:59Z")); // KST 11-10 23:59:59
        budget.tryAcquire(Instant.parse("2026-11-10T15:00:00Z")); // KST 11-11 00:00:00

        // then
        assertThat(ledger.callsOn(DAY)).isEqualTo(1);
        assertThat(ledger.callsOn(DAY.plusDays(1))).isEqualTo(1);
    }

    @Test
    void 동시에_요청해도_950번까지만_허락한다() throws Exception {
        // given
        // 한도 근처에서 경쟁해야 의미가 있어서 900번을 미리 채운다.
        jdbcTemplate.update(
                "insert into api_call_ledger (call_date, calls, created_at, updated_at)"
                        + " values (?, 900, now(3), now(3))",
                DAY);
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 160; i++) {
            results.add(
                    pool.submit(() -> {
                        start.await();
                        return budget.tryAcquire(NOON);
                    }));
        }

        // when
        start.countDown();
        int granted = 0;
        for (Future<Boolean> result : results) {
            if (result.get()) {
                granted++;
            }
        }
        pool.shutdown();

        // then
        assertThat(granted).isEqualTo(50);
        assertThat(ledger.callsOn(DAY)).isEqualTo(950);
    }
}
