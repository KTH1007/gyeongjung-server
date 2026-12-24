package com.gyeongjung.collector.infrastructure;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.collector.application.port.out.PositionSourceException.Kind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ObjectNode;

class SeoulPositionClientTest {

    private static final String KEY = "test-key-7f3a9c";
    private static final Instant NOW = Instant.parse("2026-11-10T13:14:43Z");
    private static final List<String> REQUIRED_FIELDS =
            List.of(
                    "trainNo",
                    "statnId",
                    "statnNm",
                    "trainSttus",
                    "updnLine",
                    "statnTid",
                    "statnTnm",
                    "directAt",
                    "lstcarAt",
                    "recptnDt");

    @RegisterExtension
    static WireMockExtension seoul =
            WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attachAppender() {
        logs.start();
        ((Logger) LoggerFactory.getLogger(SeoulPositionClient.class)).addAppender(logs);
    }

    @AfterEach
    void detachAppender() {
        ((Logger) LoggerFactory.getLogger(SeoulPositionClient.class)).detachAppender(logs);
    }

    @Test
    void 정상_응답의_행을_위치_이벤트로_바꾼다() {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(SeoulResponses.fromFixture(0))));

        // when
        PositionSnapshot snapshot = client().fetch();

        // then
        assertThat(snapshot.fetchedAt()).isEqualTo(NOW);
        assertThat(snapshot.events()).hasSize(26);
        assertThat(snapshot.skippedRows()).isZero();
        assertThat(snapshot.events().getFirst())
                .isEqualTo(
                        new PositionEvent(
                                "5152",
                                "1063075826",
                                "효창공원앞",
                                TrainStatus.ARRIVED,
                                Direction.TOWARD_MUNSAN,
                                "1063075335",
                                "문산",
                                false,
                                false,
                                Instant.parse("2026-11-10T13:14:29Z")));
    }

    @Test
    void 저장해_둔_응답_40개의_행을_하나도_버리지_않고_해석한다() {
        // given
        int events = 0;
        int skipped = 0;
        int express = 0;
        int lastCar = 0;

        // when
        for (int i = 0; i < SeoulResponses.FIXTURE_COUNT; i++) {
            seoul.stubFor(get(anyUrl()).willReturn(seoulJson(SeoulResponses.fromFixture(i))));
            PositionSnapshot snapshot = client().fetch();
            events += snapshot.events().size();
            skipped += snapshot.skippedRows();
            express += (int) snapshot.events().stream().filter(PositionEvent::express).count();
            lastCar += (int) snapshot.events().stream().filter(PositionEvent::lastCar).count();
        }

        // then: 파일을 직접 세어 얻은 값
        assertThat(events).isEqualTo(905);
        assertThat(skipped).isZero();
        assertThat(express).isEqualTo(41);
        assertThat(lastCar).isEqualTo(38);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenRows")
    void 해석할_수_없는_행은_건너뛰고_센다(String broken, Consumer<ObjectNode> breakRow) {
        // given: 첫 행(열차 5152)만 망가뜨린다
        String body =
                SeoulResponses.fromFixture(0, rows -> breakRow.accept((ObjectNode) rows.get(0)));
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));

        // when
        PositionSnapshot snapshot = client().fetch();

        // then
        assertThat(snapshot.events()).hasSize(25);
        assertThat(snapshot.skippedRows()).isEqualTo(1);
        assertThat(snapshot.events()).extracting(PositionEvent::trainNo).doesNotContain("5152");
    }

    @Test
    void 건너뛴_행을_모두_센다() {
        // given: 첫 행을 망가뜨리고 객체가 아닌 행을 하나 더 넣는다
        String body =
                SeoulResponses.fromFixture(
                        0,
                        rows -> {
                            ((ObjectNode) rows.get(0)).put("trainSttus", "2");
                            rows.addNull();
                        });
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));

        // when
        PositionSnapshot snapshot = client().fetch();

        // then
        assertThat(snapshot.events()).hasSize(25);
        assertThat(snapshot.skippedRows()).isEqualTo(2);
    }

    // 서울이 필드 이름을 바꾸면 이렇게 된다. 빈 결과로 넘기면 수집 성공으로 남아 아무도 모른다.
    @Test
    void 행이_있는데_하나도_해석하지_못하면_실패다() {
        // given
        String body =
                SeoulResponses.fromFixture(
                        0, rows -> rows.forEach(row -> ((ObjectNode) row).remove("trainNo")));
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> assertThat(e.getKind()).isEqualTo(Kind.MALFORMED));
    }

    static Stream<Arguments> brokenRows() {
        Stream<Arguments> missing =
                REQUIRED_FIELDS.stream()
                        .flatMap(field ->
                                Stream.of(
                                        broken(field + " 없음", row -> row.remove(field)),
                                        broken(field + " null", row -> row.putNull(field)),
                                        broken(field + " 공백", row -> row.put(field, " ")),
                                        broken(field + " 숫자", row -> row.put(field, 1))));
        Stream<Arguments> unknown =
                Stream.of(
                        broken("trainSttus 2", row -> row.put("trainSttus", "2")),
                        broken("updnLine 2", row -> row.put("updnLine", "2")),
                        broken("directAt 7", row -> row.put("directAt", "7")),
                        broken("lstcarAt 2", row -> row.put("lstcarAt", "2")),
                        broken("recptnDt 없는 날짜", row -> row.put("recptnDt", "2026-02-30 22:14:29")),
                        broken(
                                "recptnDt 다른 형식",
                                row -> row.put("recptnDt", "2026-11-10T22:14:29")));
        return Stream.concat(missing, unknown);
    }

    private static Arguments broken(String name, Consumer<ObjectNode> breakRow) {
        return Arguments.of(name, breakRow);
    }

    @Test
    void 데이터_없음_응답은_오류가_아니라_빈_스냅샷이다() {
        // given: sample 키로 실제로 받은 본문
        seoul.stubFor(
                get(anyUrl())
                        .willReturn(
                                seoulJson(
                                        "{\"status\":500,\"code\":\"INFO-200\",\"message\":\"해당하는 데이터가 없습니다.\"}")));

        // when
        PositionSnapshot snapshot = client().fetch();

        // then
        assertThat(snapshot.fetchedAt()).isEqualTo(NOW);
        assertThat(snapshot.events()).isEmpty();
        assertThat(snapshot.skippedRows()).isZero();
        assertThat(warnings()).isEmpty();
    }

    @Test
    void 결과_코드도_목록도_없는_본문은_빈_스냅샷이고_원문을_경고로_남긴다() {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson("{}")));

        // when
        PositionSnapshot snapshot = client().fetch();

        // then
        assertThat(snapshot.events()).isEmpty();
        assertThat(snapshot.skippedRows()).isZero();
        assertThat(warnings()).singleElement().asString().contains("{}");
    }

    @Test
    void 경고에_남기는_원문은_키를_가리고_앞_500자까지다() {
        // given: 키가 든 주소와 긴 값이 있는 모르는 모양의 본문
        String body =
                "{\"link\":\"http://swopenapi.seoul.go.kr/api/subway/"
                        + KEY
                        + "/json\",\"pad\":\""
                        + "a".repeat(1000)
                        + "\"}";
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));
        String masked = body.replace(KEY, "***");

        // when
        client().fetch();

        // then
        assertThat(warnings())
                .singleElement()
                .asString()
                .doesNotContain(KEY)
                .contains(masked.substring(0, 500))
                .doesNotContain(masked.substring(0, 501));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("apiErrors")
    void 오류_코드가_오면_API_오류로_알린다(String code, String body) {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> {
                            assertThat(e.getKind()).isEqualTo(Kind.API_ERROR);
                            assertThat(e.getApiCode()).isEqualTo(code);
                        })
                .hasMessageContaining(code);
    }

    // 앞의 둘은 HTTP 200으로 실제로 받은 본문이고, 셋째는 errorMessage 안에 오류 코드가 오는 경우를 가정했다.
    static Stream<Arguments> apiErrors() {
        return Stream.of(
                Arguments.of(
                        "INFO-100",
                        "{\"status\":500,\"code\":\"INFO-100\",\"message\":\"인증키가 유효하지 않습니다. 인증키가 없는 경우, 열린 데이터 광장 홈페이지에서 인증키를 신청하십시오.\",\"link\":\"\",\"developerMessage\":\"\",\"total\":0}"),
                Arguments.of(
                        "ERROR-336",
                        "{\"status\":500,\"code\":\"ERROR-336\",\"message\":\"데이터요청은 한번에 최대 1000건을 넘을 수 없습니다. 요청종료위치에서 요청시작위치를 뺀 값이 1000을 넘지 않도록 수정하세요.\",\"link\":\"\",\"developerMessage\":\"\",\"total\":0}"),
                Arguments.of(
                        "ERROR-500",
                        "{\"errorMessage\":{\"status\":500,\"code\":\"ERROR-500\",\"message\":\"서버 오류입니다.\"},\"realtimePositionList\":[]}"));
    }

    @Test
    void 응답이_읽기_시간_제한보다_늦으면_통신_실패로_알린다() {
        // given
        seoul.stubFor(
                get(anyUrl())
                        .willReturn(
                                seoulJson(SeoulResponses.fromFixture(0)).withFixedDelay(1_000)));

        // when & then
        assertThatThrownBy(() -> client(Duration.ofMillis(200)).fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> assertThat(e.getKind()).isEqualTo(Kind.TRANSPORT));
    }

    @ParameterizedTest
    @EnumSource(
            value = Fault.class,
            names = {"CONNECTION_RESET_BY_PEER", "EMPTY_RESPONSE", "RANDOM_DATA_THEN_CLOSE"})
    void 연결이_끊기거나_HTTP_응답이_아니면_통신_실패로_알린다(Fault fault) {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(aResponse().withFault(fault)));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> assertThat(e.getKind()).isEqualTo(Kind.TRANSPORT));
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 304, 404, 500, 503})
    void 오류_상태_코드면_API_오류로_알린다(int status) {
        // given
        seoul.stubFor(
                get(anyUrl())
                        .willReturn(aResponse().withStatus(status).withBody("<html>오류</html>")));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> {
                            assertThat(e.getKind()).isEqualTo(Kind.API_ERROR);
                            assertThat(e.getApiCode()).isEqualTo("HTTP-" + status);
                        });
    }

    @Test
    void 리디렉션을_따라가지_않고_API_오류로_알린다() {
        // given
        seoul.stubFor(
                get(anyUrl())
                        .willReturn(aResponse().withStatus(302).withHeader("Location", "/moved")));
        seoul.stubFor(
                get(urlEqualTo("/moved"))
                        .willReturn(seoulJson("{\"errorMessage\":{\"code\":\"INFO-200\"}}")));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> assertThat(e.getApiCode()).isEqualTo("HTTP-302"));
        seoul.verify(0, getRequestedFor(urlEqualTo("/moved")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>점검 중</html>", "{\"errorMessage\":", "not json"})
    void JSON이_아닌_본문은_깨진_응답으로_알린다(String body) {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(body)));

        // when & then
        assertThatThrownBy(() -> client().fetch())
                .isInstanceOfSatisfying(
                        PositionSourceException.class,
                        e -> assertThat(e.getKind()).isEqualTo(Kind.MALFORMED));
    }

    @Test
    void 요청_경로에_키를_넣고_한글_노선명은_인코딩한다() {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(seoulJson(SeoulResponses.fromFixture(0))));

        // when
        client().fetch();

        // then
        seoul.verify(
                getRequestedFor(
                        urlEqualTo(
                                "/api/subway/"
                                        + KEY
                                        + "/json/realtimePosition/0/300/%EA%B2%BD%EC%9D%98%EC%A4%91%EC%95%99%EC%84%A0")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    void 실패해도_예외와_원인_어디에도_키가_없다(String failure, ResponseDefinitionBuilder response) {
        // given
        seoul.stubFor(get(anyUrl()).willReturn(response));

        // when
        Throwable thrown = catchThrowable(() -> client().fetch());

        // then
        assertThat(thrown).isInstanceOf(PositionSourceException.class);
        assertThat(Stream.iterate(thrown, Objects::nonNull, Throwable::getCause))
                .allSatisfy(cause -> assertThat(cause.toString()).doesNotContain(KEY));
    }

    static Stream<Arguments> failures() {
        return Stream.of(
                Arguments.of("연결 끊김", aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)),
                Arguments.of("빈 응답", aResponse().withFault(Fault.EMPTY_RESPONSE)),
                Arguments.of("HTTP가 아닌 응답", aResponse().withFault(Fault.RANDOM_DATA_THEN_CLOSE)),
                Arguments.of("오류 상태 코드", aResponse().withStatus(503).withBody("<html>오류</html>")),
                Arguments.of("JSON이 아닌 본문", seoulJson("<html>점검 중</html>")),
                Arguments.of(
                        "오류 코드",
                        seoulJson(
                                "{\"status\":500,\"code\":\"INFO-100\",\"message\":\"인증키가 유효하지 않습니다.\"}")));
    }

    private List<String> warnings() {
        return logs.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private SeoulPositionClient client() {
        return client(Duration.ofSeconds(10));
    }

    private SeoulPositionClient client(Duration readTimeout) {
        SeoulApiProperties properties =
                new SeoulApiProperties(seoul.baseUrl(), KEY, Duration.ofSeconds(3), readTimeout);
        return new SeoulPositionClient(properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // 실제 서울 API가 주는 Content-Type 그대로
    private static ResponseDefinitionBuilder seoulJson(String body) {
        return aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json;charset=utf-8")
                .withBody(body);
    }
}
