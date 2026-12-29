package com.gyeongjung.schedule.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsNotifier;
import com.gyeongjung.station.StationLine;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionOperations;

class TimetableBatchConfigTest {

    @ParameterizedTest
    @ValueSource(strings = {"app.role=api", "timetable.batch.enabled=false"})
    void worker가_아니거나_꺼져_있으면_만들지_않고_키도_요구하지_않는다(String setting) {
        // when & then
        runner().withPropertyValues(setting)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(TimetableBatch.class);
                    assertThat(context).doesNotHaveBean(KricApiProperties.class);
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
                .withUserConfiguration(TimetableBatchConfig.class)
                .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()))
                .withBean(TransactionOperations.class, TransactionOperations::withoutTransaction)
                .withBean(StationLine.class, () -> new StationLine(List.of()))
                .withBean(OpsNotifier.class, () -> alert -> {})
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues(
                        "app.role=worker",
                        "timetable.batch.enabled=true",
                        "timetable.batch.interval=1s",
                        "kric.api.base-url=http://localhost",
                        "kric.api.key=",
                        "kric.api.connect-timeout=1s",
                        "kric.api.read-timeout=1s");
    }
}
