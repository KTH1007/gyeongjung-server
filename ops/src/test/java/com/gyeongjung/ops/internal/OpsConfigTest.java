package com.gyeongjung.ops.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.ops.OpsNotifier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OpsConfigTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner()
                    .withUserConfiguration(OpsConfig.class)
                    .withPropertyValues("ops.environment=dev");

    @Test
    void 웹훅이_비어_있으면_로그로만_알린다() {
        runner.withPropertyValues("ops.discord.webhook-url=")
                .run(context ->
                        assertThat(context.getBean(OpsNotifier.class))
                                .isInstanceOf(LoggingOpsNotifier.class));
    }

    @Test
    void 웹훅이_있으면_디스코드로_알린다() {
        runner.withPropertyValues("ops.discord.webhook-url=http://localhost:1/api/webhooks/1/fake")
                .run(context ->
                        assertThat(context.getBean(OpsNotifier.class))
                                .isInstanceOf(DiscordOpsNotifier.class));
    }
}
