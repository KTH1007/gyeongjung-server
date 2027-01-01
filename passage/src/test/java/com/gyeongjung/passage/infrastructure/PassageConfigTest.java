package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PassageConfigTest {

    @ParameterizedTest
    @ValueSource(strings = {"app.role=api", "passage.recording.enabled=false"})
    void worker가_아니거나_꺼져_있으면_기록하지_않는다(String setting) {
        // when & then
        new ApplicationContextRunner()
                .withUserConfiguration(PassageConfig.class)
                .withPropertyValues("app.role=worker", "passage.recording.enabled=true")
                .withPropertyValues(setting)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PassageRecorder.class);
                });
    }
}
