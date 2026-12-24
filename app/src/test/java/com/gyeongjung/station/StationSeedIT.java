package com.gyeongjung.station;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.shared.MySqlContainerSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class StationSeedIT extends MySqlContainerSupport {

    private static final String RECORDING = "replay/seoul-position-2026-11-10.jsonl";
    private static final Pattern STATION_ID = Pattern.compile("\"statnT?[Ii]d\": \"(\\d+)\"");

    @Autowired StationLine line;

    @Test
    void 본선은_도라산부터_지평까지_56개_역이_순서대로_있다() {
        // when
        List<Station> main = inOrder(Station::mainOrder);

        // then
        assertThat(main)
                .extracting(Station::name)
                .containsExactly(
                        ("도라산 임진강 운천 문산 파주 월롱 금촌 금릉 운정 야당 탄현 일산 풍산 백마 곡산 대곡 능곡 행신 강매"
                                        + " 한국항공대 수색 디지털미디어시티 가좌 홍대입구 서강대 공덕 효창공원앞 용산 이촌 서빙고 한남"
                                        + " 옥수 응봉 왕십리 청량리 회기 중랑 상봉 망우 양원 구리 도농 양정 덕소 도심 팔당 운길산 양수"
                                        + " 신원 국수 아신 오빈 양평 원덕 용문 지평")
                                .split(" "));
        assertThat(main.getFirst().mainOrder()).isEqualTo(1);
        assertThat(main.getLast().mainOrder()).isEqualTo(56);
    }

    @Test
    void 서울_지선은_가좌까지_본선과_순서가_같고_신촌과_서울로_끝난다() {
        // when
        List<Station> seoul = inOrder(Station::seoulOrder);

        // then
        assertThat(seoul).hasSize(25);
        assertThat(seoul.subList(0, 23))
                .allMatch(station -> station.seoulOrder().equals(station.mainOrder()));
        assertThat(seoul.subList(23, 25)).extracting(Station::name).containsExactly("신촌", "서울");
        assertThat(seoul.getLast().seoulOrder()).isEqualTo(25);
    }

    // 이 다섯 역은 서울 역 ID의 끝 세 자리로 역 코드를 만들 수 없다.
    @Test
    void 규칙과_다른_역_코드_다섯_개가_맞다() {
        assertThat(codeOf("1063075826")).isEqualTo("K311");
        assertThat(codeOf("1063075116")).isEqualTo("K210");
        assertThat(codeOf("1063075117")).isEqualTo("K209");
        assertThat(codeOf("1063080313")).isEqualTo("P313");
        assertThat(codeOf("1063080312")).isEqualTo("P314");
    }

    @Test
    void 나머지_역_코드는_서울_역_ID의_끝_세_자리다() {
        // given
        List<String> exceptions = List.of("K311", "K210", "K209", "P313", "P314", "K338");

        // when
        List<Station> regular =
                line.stations().stream()
                        .filter(station -> !exceptions.contains(station.code()))
                        .toList();

        // then
        assertThat(regular).hasSize(52);
        assertThat(regular)
                .allMatch(station ->
                        station.seoulId().equals("1063075" + station.code().substring(1)));
    }

    @Test
    void 위치를_알_수_없는_역은_도라산과_능곡과_대곡이다() {
        assertThat(line.stations())
                .filteredOn(station -> !station.observable())
                .extracting(Station::name)
                .containsExactlyInAnyOrder("도라산", "능곡", "대곡");
    }

    @Test
    void 녹화본의_모든_역과_종착역이_역_표에_있다() throws IOException {
        // given
        String recording =
                new ClassPathResource(RECORDING).getContentAsString(StandardCharsets.UTF_8);

        // when
        List<String> ids =
                STATION_ID
                        .matcher(recording)
                        .results()
                        .map(match -> match.group(1))
                        .distinct()
                        .toList();

        // then
        assertThat(ids).hasSizeGreaterThan(40);
        assertThat(ids).allMatch(id -> line.findBySeoulId(id).isPresent());
    }

    private List<Station> inOrder(Function<Station, Integer> order) {
        return line.stations().stream()
                .filter(station -> order.apply(station) != null)
                .sorted(Comparator.comparing(order))
                .toList();
    }

    private String codeOf(String seoulId) {
        return line.findBySeoulId(seoulId).orElseThrow().code();
    }
}
