package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.application.port.out.PositionSource;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SeoulApiPropertiesTest {

    private static final String KEY = "test-key-7f3a9c";
    private static final String[] VALID = {
        "app.role=worker",
        "seoul.source=live",
        "seoul.api.base-url=http://swopenapi.seoul.go.kr",
        "seoul.api.key=" + KEY,
        "seoul.api.connect-timeout=3s",
        "seoul.api.read-timeout=10s"
    };

    @Test
    void 문자열로_바꿔도_키가_없다() {
        // given
        SeoulApiProperties properties =
                new SeoulApiProperties(
                        "http://swopenapi.seoul.go.kr",
                        KEY,
                        Duration.ofSeconds(3),
                        Duration.ofSeconds(10));

        // when
        String text = properties.toString();

        // then
        assertThat(text).doesNotContain(KEY).contains("http://swopenapi.seoul.go.kr");
    }

    @Test
    void 일꾼_역할이고_실시간_소스면_설정을_읽어_서울_위치_소스를_만든다() {
        // when & then
        runner().run(context -> {
            assertThat(context).hasSingleBean(PositionSource.class);
            assertThat(context.getBean(SeoulApiProperties.class))
                    .isEqualTo(
                            new SeoulApiProperties(
                                    "http://swopenapi.seoul.go.kr",
                                    KEY,
                                    Duration.ofSeconds(3),
                                    Duration.ofSeconds(10)));
        });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidSettings")
    void 설정이_틀리면_기동이_실패하고_어느_칸인지_알리되_키는_남기지_않는다(String setting, String field) {
        // when & then
        runner(setting)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .rootCause()
                            .isInstanceOf(BindValidationException.class)
                            .hasMessageContaining(field);
                    assertThat(
                                    Stream.iterate(
                                            context.getStartupFailure(),
                                            Objects::nonNull,
                                            Throwable::getCause))
                            .allSatisfy(cause -> assertThat(cause.toString()).doesNotContain(KEY));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"app.role=api", "seoul.source=replay"})
    void 일꾼이_아니거나_실시간_소스가_아니면_만들지_않고_키도_요구하지_않는다(String setting) {
        // when & then
        runner(setting, "seoul.api.key=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(PositionSource.class);
                    assertThat(context).doesNotHaveBean(SeoulApiProperties.class);
                });
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                Arguments.of("seoul.api.base-url=", "baseUrl"),
                Arguments.of("seoul.api.key=", "key"),
                Arguments.of("seoul.api.connect-timeout=0s", "connectTimeout"),
                Arguments.of("seoul.api.read-timeout=0s", "readTimeout"),
                Arguments.of("seoul.api.read-timeout=-1s", "readTimeout"),
                Arguments.of("seoul.api.read-timeout=999us", "readTimeout"));
    }

    // 뒤에 준 값이 앞의 정상 값을 덮어쓴다.
    private ApplicationContextRunner runner(String... settings) {
        return new ApplicationContextRunner()
                .withUserConfiguration(SeoulApiConfig.class)
                .withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues(VALID)
                .withPropertyValues(settings);
    }
}
