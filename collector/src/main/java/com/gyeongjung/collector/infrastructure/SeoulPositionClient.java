package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.shared.logging.SecretMasker;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
public class SeoulPositionClient implements PositionSource {

    private static final String LINE = "경의중앙선";

    // 노선에 동시에 다니는 열차가 수십 대라 300이면 한 번에 모두 받는다.
    private static final String PATH = "/api/subway/{key}/json/realtimePosition/0/300/{line}";

    private static final String OK = "INFO-000";
    private static final String NO_DATA = "INFO-200";

    // 매분 남을 수 있어 모양을 알아볼 만큼만 남긴다.
    private static final int LOGGED_BODY_LIMIT = 500;

    private final RestClient restClient;
    private final String key;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public SeoulPositionClient(SeoulApiProperties properties, Clock clock) {
        SimpleClientHttpRequestFactory requestFactory =
                new SimpleClientHttpRequestFactory() {
                    @Override
                    protected void prepareConnection(
                            HttpURLConnection connection, String httpMethod) throws IOException {
                        super.prepareConnection(connection, httpMethod);
                        // 3xx를 처음 받은 그대로 봐야 해서 GET 리디렉션 자동 추적을 끈다.
                        connection.setInstanceFollowRedirects(false);
                    }
                };
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        this.restClient =
                RestClient.builder()
                        .baseUrl(properties.baseUrl())
                        .requestFactory(requestFactory)
                        .build();
        this.key = properties.key();
        this.clock = clock;
    }

    @Override
    public PositionSnapshot fetch() {
        String body = request();
        Instant fetchedAt = clock.instant();
        JsonNode root = parse(body);
        JsonNode rows = root.path("realtimePositionList");
        String code = result(root, "code");
        if (NO_DATA.equals(code)) {
            return new PositionSnapshot(fetchedAt, List.of(), 0);
        }
        if (code == null && rows.isMissingNode()) {
            // 실제로 왔지만 아직 정체를 모르는 응답이라 원문을 남긴다.
            log.warn("서울 위치 응답에 결과 코드도 목록도 없다: {}", head(body));
            return new PositionSnapshot(fetchedAt, List.of(), 0);
        }
        if (code != null && !OK.equals(code)) {
            throw PositionSourceException.apiError(
                    code, "서울 위치 API 오류 " + code + ": " + result(root, "message"));
        }
        List<PositionEvent> events =
                rows.values().stream()
                        .map(SeoulPositionRow::toEvent)
                        .flatMap(Optional::stream)
                        .toList();
        if (events.isEmpty() && !rows.isEmpty()) {
            // 응답 형식이 바뀐 것이다. 빈 결과로 넘기면 수집 성공으로 남아 끊김 알림이 가지 않는다.
            throw PositionSourceException.malformed(
                    "서울 위치 " + rows.size() + "건을 하나도 해석하지 못했다", null);
        }
        return new PositionSnapshot(fetchedAt, events, rows.size() - events.size());
    }

    private String request() {
        ResponseEntity<String> response;
        try {
            response = restClient.get().uri(PATH, key, LINE).retrieve().toEntity(String.class);
        } catch (RestClientResponseException e) {
            throw httpError(e.getStatusCode());
        } catch (RestClientException | IllegalArgumentException e) {
            // 응답이 HTTP 형식이 아니면 Spring이 상태 코드 -1을 감싸지 않고 IllegalArgumentException으로 던진다.
            throw PositionSourceException.transport("서울 위치 API 통신 실패: " + rootCause(e), null);
        }
        // 기본 처리기는 4xx와 5xx만 예외로 바꿔서 3xx는 여기서 거른다.
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw httpError(response.getStatusCode());
        }
        return response.getBody();
    }

    private PositionSourceException httpError(HttpStatusCode status) {
        String code = "HTTP-" + status.value();
        return PositionSourceException.apiError(code, "서울 위치 API 오류 " + code);
    }

    // Spring 예외 메시지에는 키가 든 요청 주소가 있어서, 원인 예외를 달지 않고 가장 안쪽 원인만 글로 남긴다.
    private String rootCause(Throwable e) {
        Throwable root = NestedExceptionUtils.getMostSpecificCause(e);
        return (root.getClass().getSimpleName() + ": " + root.getMessage()).replace(key, "***");
    }

    private JsonNode parse(String body) {
        if (body == null) {
            throw PositionSourceException.malformed("서울 위치 응답 본문이 비었다", null);
        }
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            throw PositionSourceException.malformed("서울 위치 응답이 JSON이 아니다", e);
        }
    }

    // 정상 응답은 errorMessage 안에, 오류 응답은 최상위에 결과를 둔다.
    private static String result(JsonNode root, String field) {
        JsonNode value = root.path("errorMessage").path(field);
        if (value.isMissingNode()) {
            value = root.path(field);
        }
        return value.isString() ? value.asString() : null;
    }

    private static String head(String body) {
        String masked = SecretMasker.mask(body);
        return masked.substring(0, Math.min(masked.length(), LOGGED_BODY_LIMIT));
    }
}
