package com.gyeongjung.station;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StationLineTest {

    // 순서 값은 실제 노선과 같다. 가좌까지는 본선과 서울 지선이 같은 길이다.
    private final StationLine line =
            new StationLine(
                    List.of(
                            station("도라산", 1, 1),
                            station("문산", 4, 4),
                            station("수색", 21, 21),
                            station("가좌", 23, 23),
                            station("홍대입구", 24, null),
                            station("서강대", 25, null),
                            station("공덕", 26, null),
                            station("효창공원앞", 27, null),
                            station("용산", 28, null),
                            station("구리", 41, null),
                            station("덕소", 44, null),
                            station("양평", 53, null),
                            station("지평", 56, null),
                            station("신촌", null, 24),
                            station("서울", null, 25)));

    @Test
    void 용문행이_홍대입구에_있으면_공덕까지_두_정거장이다() {
        // when
        Optional<Approach> approach = approach("홍대입구", "지평", "공덕");

        // then
        assertThat(approach).isPresent();
        assertThat(approach.get().direction()).isEqualTo(LineDirection.YONGMUN);
        assertThat(approach.get().stopsAway()).isEqualTo(2);
        assertThat(approach.get().current().name()).isEqualTo("홍대입구");
        assertThat(approach.get().destination().name()).isEqualTo("지평");
    }

    @Test
    void 요청한_역에_있는_열차는_영_정거장이다() {
        // when
        Optional<Approach> approach = approach("공덕", "지평", "공덕");

        // then
        assertThat(approach.map(Approach::stopsAway)).contains(0);
    }

    @Test
    void 이미_지나간_열차는_나오지_않는다() {
        assertThat(approach("용산", "지평", "공덕")).isEmpty();
    }

    @Test
    void 종착역이_요청한_역보다_앞이면_나오지_않는다() {
        assertThat(approach("구리", "덕소", "양평")).isEmpty();
    }

    @Test
    void 요청한_역이_종착역이면_나오지_않는다() {
        assertThat(approach("구리", "덕소", "덕소")).isEmpty();
    }

    @Test
    void 종착역에_도착한_열차는_나오지_않는다() {
        assertThat(approach("덕소", "덕소", "덕소")).isEmpty();
    }

    @Test
    void 서울행은_홍대입구에서_나오지_않고_신촌에서는_나온다() {
        assertThat(approach("수색", "서울", "홍대입구")).isEmpty();
        assertThat(approach("수색", "서울", "신촌").map(Approach::stopsAway)).contains(3);
    }

    @Test
    void 서울에서_출발한_문산행은_가좌에서_문산_방향이다() {
        // when
        Optional<Approach> approach = approach("서울", "문산", "가좌");

        // then
        assertThat(approach.map(Approach::direction)).contains(LineDirection.MUNSAN);
        assertThat(approach.map(Approach::stopsAway)).contains(2);
    }

    // 이 열차(5301, 5303)는 서울 API의 방향값이 효창공원앞부터 문산 방향으로 바뀐다.
    @Test
    void 용산행은_효창공원앞에서도_용문_방향이다() {
        // when
        Optional<Approach> approach = approach("효창공원앞", "용산", "효창공원앞");

        // then
        assertThat(approach.map(Approach::direction)).contains(LineDirection.YONGMUN);
    }

    @Test
    void 모르는_역이나_종착역이면_비어_있다() {
        assertThat(approach("없는역", "지평", "공덕")).isEmpty();
        assertThat(approach("홍대입구", "없는역", "공덕")).isEmpty();
        assertThat(approach("홍대입구", "지평", "없는역")).isEmpty();
    }

    @Test
    void 끝_역은_방향이_하나다() {
        assertThat(line.directionsOf("도라산")).containsExactly(LineDirection.YONGMUN);
        assertThat(line.directionsOf("지평")).containsExactly(LineDirection.MUNSAN);
        assertThat(line.directionsOf("서울")).containsExactly(LineDirection.MUNSAN);
        assertThat(line.directionsOf("신촌"))
                .containsExactly(LineDirection.MUNSAN, LineDirection.YONGMUN);
    }

    private Optional<Approach> approach(String current, String destination, String target) {
        return line.approach(seoulId(current), seoulId(destination), target);
    }

    // 이름을 역 코드로 써서 시험이 역 이름으로 읽히게 한다. 도라산은 실제처럼 서울 역 ID가 없다.
    private static Station station(String name, Integer mainOrder, Integer seoulOrder) {
        String seoulId = name.equals("도라산") ? null : seoulId(name);
        return new Station(name, seoulId, name, mainOrder, seoulOrder, true);
    }

    private static String seoulId(String name) {
        return "seoul-" + name;
    }
}
