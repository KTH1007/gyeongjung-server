package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsNotifier;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionOperations;

class HolidayBatchConfigTest {

    @ParameterizedTest
    @ValueSource(strings = {"app.role=api", "holiday.batch.enabled=false"})
    void worker가_아니거나_꺼져_있으면_만들지_않고_키도_요구하지_않는다(String setting) {
        // when & then
        runner().withPropertyValues(setting)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(HolidayBatch.class);
                    assertThat(context).doesNotHaveBean(HolidayApiProperties.class);
                });
    }

    @Test
    void 켰는데_키가_비면_기동이_실패하고_어느_칸인지_알린다() {
        // when & then
        runner().run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(BindValidationException.class)
                    .hasMessageContaining("key");
        });
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withUserConfiguration(HolidayBatchConfig.class)
                .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()))
                .withBean(TransactionOperations.class, TransactionOperations::withoutTransaction)
                .withBean(OpsNotifier.class, () -> alert -> {})
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues(
                        "app.role=worker",
                        "holiday.batch.enabled=true",
                        "holiday.api.base-url=http://localhost",
                        "holiday.api.key=",
                        "holiday.api.connect-timeout=1s",
                        "holiday.api.read-timeout=1s");
    }
}
