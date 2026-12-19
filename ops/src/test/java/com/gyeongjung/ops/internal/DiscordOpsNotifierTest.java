package com.gyeongjung.ops.internal;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.gyeongjung.ops.OpsAlert;
import com.gyeongjung.ops.OpsAlert.Severity;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

class DiscordOpsNotifierTest {

    // 실제 디스코드로는 보내지 않는다. 토큰 모양의 가짜 경로로 노출 여부만 본다.
    private static final String WEBHOOK_PATH = "/api/webhooks/123/fake-token-9x7";

    @RegisterExtension
    static WireMockExtension discord =
            WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private DiscordOpsNotifier notifier;

    @BeforeEach
    void setUp() {
        logs.start();
        ((Logger) LoggerFactory.getLogger(DiscordOpsNotifier.class)).addAppender(logs);
        notifier = new DiscordOpsNotifier(discord.baseUrl() + WEBHOOK_PATH, "dev");
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(DiscordOpsNotifier.class)).detachAppender(logs);
    }

    @Test
    void 제목에_환경_이름과_심각도를_붙여_content로_보낸다() {
        // given
        discord.stubFor(post(WEBHOOK_PATH).willReturn(aResponse().withStatus(204)));

        // when
        notifier.notify(new OpsAlert(Severity.WARN, "수집 끊김", "서울 호출이 5분째 실패"));

        // then
        discord.verify(
                postRequestedFor(urlEqualTo(WEBHOOK_PATH))
                        .withRequestBody(
                                equalToJson(
                                        "{\"content\": \"[dev] WARN 수집 끊김\\n서울 호출이 5분째 실패\"}")));
    }

    @Test
    void 디스코드_길이_제한_2000자로_자른다() {
        // given
        discord.stubFor(post(WEBHOOK_PATH).willReturn(aResponse().withStatus(204)));

        // when
        notifier.notify(new OpsAlert(Severity.WARN, "긴 알림", "가".repeat(3000)));

        // then
        String body = discord.getAllServeEvents().getFirst().getRequest().getBodyAsString();
        assertThat(JsonPath.read(body, "$.content").toString()).hasSize(2000);
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500})
    void 디스코드가_실패해도_예외_없이_한_번만_보낸다(int status) {
        // given
        discord.stubFor(post(WEBHOOK_PATH).willReturn(aResponse().withStatus(status)));

        // when & then
        assertThatCode(() -> notifier.notify(new OpsAlert(Severity.CRITICAL, "제목", "내용")))
                .doesNotThrowAnyException();
        discord.verify(1, postRequestedFor(urlEqualTo(WEBHOOK_PATH)));
    }

    @Test
    void 연결이_끊겨도_예외가_없다() {
        // given
        discord.stubFor(
                post(WEBHOOK_PATH)
                        .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        // when & then
        assertThatCode(() -> notifier.notify(new OpsAlert(Severity.WARN, "제목", "내용")))
                .doesNotThrowAnyException();
    }

    @Test
    void 실패를_WARN으로_남기되_웹훅_주소는_남기지_않는다() {
        // given
        discord.stubFor(
                post(WEBHOOK_PATH)
                        .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        // when
        notifier.notify(new OpsAlert(Severity.WARN, "수집 끊김", "내용"));

        // then
        assertThat(logs.list)
                .anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage()).contains("수집 끊김");
                });
        assertThat(logs.list)
                .allSatisfy(event -> {
                    assertThat(event.getFormattedMessage()).doesNotContain("fake-token-9x7");
                    assertThat(event.getThrowableProxy()).isNull();
                });
    }
}
