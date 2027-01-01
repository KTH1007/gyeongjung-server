package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.application.TimetableRow;
import com.gyeongjung.schedule.application.port.out.TimetableSource;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
class KricTimetableClient implements TimetableSource {

    // 경의중앙선(K4, 코레일 KR) 시간표만 받으므로 노선을 고정한다.
    private static final String PATH =
            "/openapi/trainUseInfo/subwayTimetable"
                    + "?serviceKey={key}&format=json&railOprIsttCd=KR&lnCd=K4"
                    + "&stinCd={station}&dayCd={day}";
    private static final String OK = "00";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

    // 시간표의 K5143은 실시간 위치의 5143과 같은 열차다.
    private static final String TRAIN_NO_PREFIX = "K";

    private final RestClient restClient;
    private final String key;
    private final JsonMapper json = JsonMapper.builder().build();

    KricTimetableClient(KricApiProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        this.restClient =
                RestClient.builder()
                        .baseUrl(properties.baseUrl())
                        .requestFactory(requestFactory)
                        .build();
        this.key = properties.key();
    }

    @Override
    public List<TimetableRow> fetch(TimetableKind kind, String stationCode) {
        JsonNode response = parse(request(kind, stationCode));
        String code = response.path("header").path("resultCode").asString("");
        if (!OK.equals(code)) {
            throw new IllegalStateException("KRIC 시간표 오류: 역 " + stationCode + ", 결과 코드 " + code);
        }
        JsonNode items = response.path("body");
        List<TimetableRow> rows = withoutConflicts(stationCode, items);
        if (rows.isEmpty()) {
            throw new IllegalStateException("KRIC 시간표가 비었다: 역 " + stationCode);
        }
        return rows;
    }

    // 같은 열차가 다른 시각으로 두 번 오면 어느 쪽이 맞는지 알 수 없다. 틀린 시각으로 지연을 계산하지 않게 그 열차만 뺀다.
    private static List<TimetableRow> withoutConflicts(String stationCode, JsonNode items) {
        Map<String, TimetableRow> rows = new LinkedHashMap<>();
        Set<String> conflicts = new HashSet<>();
        for (JsonNode item : items) {
            TimetableRow row = toRow(item);
            TimetableRow previous = rows.putIfAbsent(row.trainNo(), row);
            if (previous != null && !previous.equals(row)) {
                conflicts.add(row.trainNo());
            }
        }
        if (!conflicts.isEmpty()) {
            log.warn("KRIC 시간표에서 시각이 엇갈리는 열차를 뺐다: 역 {}, 열차 {}", stationCode, conflicts);
            rows.keySet().removeAll(conflicts);
        }
        return new ArrayList<>(rows.values());
    }

    private byte[] request(TimetableKind kind, String stationCode) {
        return restClient
                .get()
                .uri(PATH, key, stationCode, dayCode(kind))
                .retrieve()
                .body(byte[].class);
    }

    private static String dayCode(TimetableKind kind) {
        return switch (kind) {
            case WEEKDAY -> "8";
            case HOLIDAY -> "9";
        };
    }

    private JsonNode parse(byte[] body) {
        if (body == null) {
            throw new IllegalStateException("KRIC 시간표 응답 본문이 비었다");
        }
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            throw new IllegalStateException("KRIC 시간표 응답이 JSON이 아니다", e);
        }
    }

    private static TimetableRow toRow(JsonNode item) {
        String trainNo = item.path("trnNo").asString("");
        if (!trainNo.startsWith(TRAIN_NO_PREFIX)) {
            throw new IllegalStateException("KRIC 열차번호 형식이 다르다: " + trainNo);
        }
        ScheduledStop stop = new ScheduledStop(seconds(item, "arvTm"), seconds(item, "dptTm"));
        return new TimetableRow(trainNo.substring(TRAIN_NO_PREFIX.length()), stop);
    }

    private static Integer seconds(JsonNode item, String field) {
        JsonNode value = item.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        return ServiceCalendar.secondsOfServiceDay(LocalTime.parse(value.asString(), TIME));
    }
}
