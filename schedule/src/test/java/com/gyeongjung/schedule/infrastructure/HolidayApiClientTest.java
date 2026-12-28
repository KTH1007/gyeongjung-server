package com.gyeongjung.schedule.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.gyeongjung.schedule.application.Holiday;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class HolidayApiClientTest {

    // 발급되는 키에는 +, /, =가 들어 있어 그대로 보내면 서버가 다른 값으로 읽는다.
    private static final String KEY = "ab+c/d==";
    private static final String ENCODED_KEY = "ab%2Bc%2Fd%3D%3D";
    private static final YearMonth OCTOBER = YearMonth.of(2026, 10);
    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    @RegisterExtension
    static WireMockExtension api =
            WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @Test
    void 대체공휴일까지_공휴일로_바꾼다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(xml(saved("holiday-2026-10.xml"))));

        // when
        List<Holiday> holidays = client().fetch(OCTOBER);

        // then
        assertThat(holidays)
                .containsExactly(
                        new Holiday(LocalDate.of(2026, 10, 3), "개천절"),
                        new Holiday(LocalDate.of(2026, 10, 5), "대체공휴일(개천절)"),
                        new Holiday(LocalDate.of(2026, 10, 9), "한글날"));
    }

    @Test
    void 공휴일이_없는_달은_빈_목록이다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(xml(saved("holiday-2026-11.xml"))));

        // when
        List<Holiday> holidays = client().fetch(NOVEMBER);

        // then
        assertThat(holidays).isEmpty();
    }

    @Test
    void 쉬지_않는_날은_넣지_않는다() throws IOException {
        // given
        String october = new String(saved("holiday-2026-10.xml"), StandardCharsets.UTF_8);
        String notHoliday =
                october.replaceFirst("<isHoliday>Y</isHoliday>", "<isHoliday>N</isHoliday>");
        api.stubFor(get(anyUrl()).willReturn(xml(notHoliday.getBytes(StandardCharsets.UTF_8))));

        // when
        List<Holiday> holidays = client().fetch(OCTOBER);

        // then
        assertThat(holidays).extracting(Holiday::name).containsExactly("대체공휴일(개천절)", "한글날");
    }

    @Test
    void 키의_특수문자를_바꿔서_그_달을_요청한다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(xml(saved("holiday-2026-11.xml"))));

        // when
        client().fetch(YearMonth.of(2027, 2));

        // then
        api.verify(
                getRequestedFor(
                        urlEqualTo(
                                "/B090041/openapi/service/SpcdeInfoService/getRestDeInfo"
                                        + "?serviceKey="
                                        + ENCODED_KEY
                                        + "&solYear=2027&solMonth=02&numOfRows=50")));
    }

    @Test
    void 결과_코드가_정상이_아니면_실패한다() {
        // given
        String limited =
                "<response><header><resultCode>22</resultCode><resultMsg>LIMITED</resultMsg>"
                        + "</header></response>";
        api.stubFor(get(anyUrl()).willReturn(xml(limited.getBytes(StandardCharsets.UTF_8))));

        // when, then
        assertThatThrownBy(() -> client().fetch(OCTOBER)).hasMessageContaining("22");
    }

    @Test
    void 등록되지_않은_키면_상태_코드를_남기고_실패한다() {
        // given
        api.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(403)));

        // when, then
        assertThatThrownBy(() -> client().fetch(OCTOBER)).hasMessageContaining("403");
    }

    @Test
    void 서버_파일을_읽게_하는_XML은_거부한다() {
        // given
        String attack =
                "<!DOCTYPE r [<!ENTITY f SYSTEM \"file:///etc/hosts\">]>"
                        + "<response><resultCode>&f;</resultCode></response>";
        api.stubFor(get(anyUrl()).willReturn(xml(attack.getBytes(StandardCharsets.UTF_8))));

        // when, then
        assertThatThrownBy(() -> client().fetch(OCTOBER)).hasMessageContaining("XML이 아니다");
    }

    // Spring이 예외에 적는 주소에서 쿼리를 빼 주는 것에 기대고 있어, 바뀌면 여기서 알아챈다.
    @ParameterizedTest
    @MethodSource("failures")
    void 실패해도_예외와_원인_어디에도_키가_없다(ResponseDefinitionBuilder failure) {
        // given
        api.stubFor(get(anyUrl()).willReturn(failure));

        // when
        Throwable thrown = catchThrowable(() -> client().fetch(OCTOBER));

        // then
        assertThat(thrown).isNotNull();
        assertThat(Stream.iterate(thrown, Objects::nonNull, Throwable::getCause))
                .allSatisfy(cause -> assertThat(cause.toString()).doesNotContain(KEY, ENCODED_KEY));
    }

    private static Stream<ResponseDefinitionBuilder> failures() {
        return Stream.of(
                aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER),
                aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK),
                aResponse().withStatus(403));
    }

    private static HolidayApiClient client() {
        return new HolidayApiClient(
                new HolidayApiProperties(
                        api.baseUrl(), KEY, Duration.ofSeconds(2), Duration.ofSeconds(2)));
    }

    // 실제 서버처럼 문자 집합을 알려 주지 않는다.
    private static ResponseDefinitionBuilder xml(byte[] body) {
        return aResponse().withHeader("Content-Type", "application/xml").withBody(body);
    }

    private static byte[] saved(String file) throws IOException {
        try (InputStream in = HolidayApiClientTest.class.getResourceAsStream("/holiday/" + file)) {
            return in.readAllBytes();
        }
    }
}
