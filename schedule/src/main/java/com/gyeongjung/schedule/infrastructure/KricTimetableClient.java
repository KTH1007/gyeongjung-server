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

    private static final String PATH =
            "/openapi/trainUseInfo/subwayTimetable"
                    + "?serviceKey={key}&format=json&railOprIsttCd=KR&lnCd={line}"
                    + "&stinCd={station}&dayCd={day}";
    private static final String OK = "00";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

    private static final String GYEONGUI_JUNGANG = "K4";
    private static final String SEOHAE = "WS";

    // 일산행은 경의중앙선 선로를 같이 쓰는 서해선 열차라, 서는 네 역은 서해선 시간표도 받아야 한다.
    private static final Map<String, String> SEOHAE_STATIONS =
            Map.of("K323", "S10", "K324", "S09", "K325", "S08", "K326", "S07");

    // 시간표의 K5143은 실시간 위치의 5143과 같은 열차다.
    private static final String TRAIN_NO_PREFIX = "K";

    // 임진강 셔틀(26)과 일산행(71)은 KRIC이 홀수와 짝수를 실시간 위치와 반대로 쓴다.
    private static final Set<String> SWAPPED_SERIES = Set.of("26", "71");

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

    // 저장할 때 역의 시간표를 통째로 바꾸므로, 한 노선이라도 받지 못하면 예외로 끝나야 한다.
    @Override
    public List<TimetableRow> fetch(TimetableKind kind, String stationCode) {
        List<TimetableRow> rows = new ArrayList<>(fetchLine(kind, GYEONGUI_JUNGANG, stationCode));
        String seohaeStation = SEOHAE_STATIONS.get(stationCode);
        if (seohaeStation != null) {
            rows.addAll(fetchLine(kind, SEOHAE, seohaeStation));
        }
        return rows;
    }

    private List<TimetableRow> fetchLine(TimetableKind kind, String line, String stationCode) {
        JsonNode response = parse(request(kind, line, stationCode));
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

    private byte[] request(TimetableKind kind, String line, String stationCode) {
        return restClient
                .get()
                .uri(PATH, key, line, stationCode, dayCode(kind))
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
        return new TimetableRow(realtimeNo(trainNo.substring(TRAIN_NO_PREFIX.length())), stop);
    }

    private static String realtimeNo(String trainNo) {
        if (!SWAPPED_SERIES.contains(trainNo.substring(0, 2))) {
            return trainNo;
        }
        int number = Integer.parseInt(trainNo);
        boolean odd = number % 2 == 1;
        return String.valueOf(odd ? number + 1 : number - 1);
    }

    private static Integer seconds(JsonNode item, String field) {
        JsonNode value = item.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        return ServiceCalendar.secondsOfServiceDay(LocalTime.parse(value.asString(), TIME));
    }
}
