package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.schedule.application.Holiday;
import com.gyeongjung.schedule.application.RefreshHolidaysUseCase;
import com.gyeongjung.schedule.application.port.out.BatchHistory;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class RefreshHolidaysTransactionIT extends MySqlContainerSupport {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionOperations transactions;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from holiday");
    }

    @Test
    void 성공_기록에_실패하면_공휴일도_되돌린다() {
        // given
        RefreshHolidaysUseCase useCase =
                new RefreshHolidaysUseCase(
                        month -> List.of(new Holiday(month.atDay(1), "공휴일")),
                        new JdbcHolidayStore(jdbcTemplate),
                        new FailingHistory(),
                        transactions,
                        alert -> {},
                        Clock.systemUTC());

        // when
        useCase.refreshIfDue();

        // then
        assertThat(jdbcTemplate.queryForObject("select count(*) from holiday", Integer.class))
                .isZero();
    }

    private static final class FailingHistory implements BatchHistory {

        @Override
        public Optional<Instant> lastSuccess(String batch) {
            return Optional.empty();
        }

        @Override
        public void recordSuccess(String batch, Instant at) {
            throw new IllegalStateException("기록 실패");
        }
    }
}
