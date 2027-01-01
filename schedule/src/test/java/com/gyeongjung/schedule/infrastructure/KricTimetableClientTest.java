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
import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.TimetableRow;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class KricTimetableClientTest {

    private static final String KEY = "$2a$10$ab/c+d.e";
    private static final String ENCODED_KEY = "%242a%2410%24ab%2Fc%2Bd.e";
    private static final String GURI = "K123";
    private static final String MUNSAN = "K335";
    private static final String GEUMNEUNG = "K330";

    @RegisterExtension
    static WireMockExtension api =
            WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @Test
    void 열차번호에서_K를_떼고_시각을_초로_바꾼다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("K123-8.json"))));

        // when
        List<TimetableRow> rows = client().fetch(TimetableKind.WEEKDAY, GURI);

        // then
        assertThat(rows)
                .containsExactly(
                        new TimetableRow("5001", stop(at(5, 17, 0), at(5, 17, 30))),
                        new TimetableRow("5005", stop(at(5, 59, 30), at(6, 0, 0))));
    }

    @Test
    void 자정이_지난_시각은_24시를_넘겨_센다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("K123-9.json"))));

        // when
        List<TimetableRow> rows = client().fetch(TimetableKind.HOLIDAY, GURI);

        // then
        assertThat(rows).contains(new TimetableRow("5143", stop(at(24, 17, 0), at(24, 17, 30))));
    }

    @Test
    void 시발역은_출발만_종착역은_도착만_있다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("K335-8.json"))));

        // when
        List<TimetableRow> rows = client().fetch(TimetableKind.WEEKDAY, MUNSAN);

        // then
        assertThat(rows)
                .containsExactlyInAnyOrder(
                        new TimetableRow("2201", stop(null, at(5, 7, 0))),
                        new TimetableRow("2202", stop(at(6, 46, 30), null)),
                        new TimetableRow("5158", stop(at(24, 4, 30), null)));
    }

    // 실제 금릉 평일 응답에서 2201이 05:20과 05:38로 두 번 왔다.
    @Test
    void 같은_열차가_다른_시각으로_두_번_오면_그_열차만_뺀다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("K330-8.json"))));

        // when
        List<TimetableRow> rows = client().fetch(TimetableKind.WEEKDAY, GEUMNEUNG);

        // then
        assertThat(rows)
                .containsExactly(new TimetableRow("5011", stop(at(5, 24, 0), at(5, 24, 30))));
    }

    @Test
    void 똑같은_행이_두_번_오면_하나만_남긴다() throws IOException {
        // given
        String repeated =
                new String(saved("K330-8.json"), StandardCharsets.UTF_8)
                        .replace("053800", "052000")
                        .replace("053830", "052030");
        api.stubFor(get(anyUrl()).willReturn(json(repeated.getBytes(StandardCharsets.UTF_8))));

        // when
        List<TimetableRow> rows = client().fetch(TimetableKind.WEEKDAY, GEUMNEUNG);

        // then
        assertThat(rows)
                .containsExactly(
                        new TimetableRow("2201", stop(at(5, 20, 0), at(5, 20, 30))),
                        new TimetableRow("5011", stop(at(5, 24, 0), at(5, 24, 30))));
    }

    // 빈 목록을 돌려주면 저장된 시간표가 지워진다.
    @Test
    void 빼고_남은_열차가_없으면_실패다() throws IOException {
        // given
        String onlyRepeated =
                new String(saved("K330-8.json"), StandardCharsets.UTF_8).replace("K5011", "K2201");
        api.stubFor(get(anyUrl()).willReturn(json(onlyRepeated.getBytes(StandardCharsets.UTF_8))));

        // when, then
        assertThatThrownBy(() -> client().fetch(TimetableKind.WEEKDAY, GEUMNEUNG))
                .hasMessageContaining("K330");
    }

    @ParameterizedTest
    @CsvSource({"WEEKDAY, 8", "HOLIDAY, 9"})
    void 키의_특수문자를_바꿔서_그_역과_표를_요청한다(TimetableKind kind, String dayCode) throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("K123-8.json"))));

        // when
        client().fetch(kind, GURI);

        // then
        api.verify(
                getRequestedFor(
                        urlEqualTo(
                                "/openapi/trainUseInfo/subwayTimetable?serviceKey="
                                        + ENCODED_KEY
                                        + "&format=json&railOprIsttCd=KR&lnCd=K4&stinCd=K123&dayCd="
                                        + dayCode)));
    }

    @Test
    void 데이터가_없다는_응답은_실패다() throws IOException {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(saved("no-data.json"))));

        // when, then
        assertThatThrownBy(() -> client().fetch(TimetableKind.WEEKDAY, GURI))
                .hasMessageContaining("K123")
                .hasMessageContaining("03");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"header\":{\"resultCode\":\"00\"}}",
                "{\"header\":{\"resultCode\":\"00\"},\"body\":[]}",
                "{}",
                "",
                "<html>점검 중</html>"
            })
    void 시간표가_없는_응답은_실패다(String body) {
        // given
        api.stubFor(get(anyUrl()).willReturn(json(body.getBytes(StandardCharsets.UTF_8))));

        // when, then
        assertThatThrownBy(() -> client().fetch(TimetableKind.WEEKDAY, GURI))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 열차번호_형식이_다르면_실패다() throws IOException {
        // given
        String changed =
                new String(saved("K123-8.json"), StandardCharsets.UTF_8).replace("K5001", "5001");
        api.stubFor(get(anyUrl()).willReturn(json(changed.getBytes(StandardCharsets.UTF_8))));

        // when, then
        assertThatThrownBy(() -> client().fetch(TimetableKind.WEEKDAY, GURI))
                .hasMessageContaining("열차번호");
    }

    // Spring이 예외에 적는 주소에서 쿼리를 빼 주는 것에 기대고 있어, 바뀌면 여기서 알아챈다.
    @ParameterizedTest
    @MethodSource("failures")
    void 실패해도_예외와_원인_어디에도_키가_없다(ResponseDefinitionBuilder failure) {
        // given
        api.stubFor(get(anyUrl()).willReturn(failure));

        // when
        Throwable thrown = catchThrowable(() -> client().fetch(TimetableKind.WEEKDAY, GURI));

        // then
        assertThat(thrown).isNotNull();
        assertThat(Stream.iterate(thrown, Objects::nonNull, Throwable::getCause))
                .allSatisfy(cause -> assertThat(cause.toString()).doesNotContain(KEY, ENCODED_KEY));
    }

    @Test
    void 설정을_출력해도_키가_없다() {
        assertThat(properties().toString()).doesNotContain(KEY);
    }

    private static Stream<ResponseDefinitionBuilder> failures() {
        return Stream.of(
                aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER),
                aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK),
                aResponse().withStatus(403));
    }

    private static KricTimetableClient client() {
        return new KricTimetableClient(properties());
    }

    private static KricApiProperties properties() {
        return new KricApiProperties(
                api.baseUrl(), KEY, Duration.ofSeconds(2), Duration.ofSeconds(2));
    }

    private static ScheduledStop stop(Integer arrivalSeconds, Integer departureSeconds) {
        return new ScheduledStop(arrivalSeconds, departureSeconds);
    }

    private static int at(int hour, int minute, int second) {
        return hour * 3600 + minute * 60 + second;
    }

    private static ResponseDefinitionBuilder json(byte[] body) {
        return aResponse().withBody(body);
    }

    private static byte[] saved(String file) throws IOException {
        try (InputStream in = KricTimetableClientTest.class.getResourceAsStream("/kric/" + file)) {
            return in.readAllBytes();
        }
    }
}
