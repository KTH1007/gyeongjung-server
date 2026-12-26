package com.gyeongjung.status.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.RecentPositions;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.shared.BusinessException;
import com.gyeongjung.shared.CommonErrorCode;
import com.gyeongjung.shared.MutableClock;
import com.gyeongjung.station.LineDirection;
import com.gyeongjung.station.Station;
import com.gyeongjung.station.StationLine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class ApproachingTrainsQueryTest {

    // KST 2026-12-24 12:00
    private static final Instant NOW = Instant.parse("2026-12-24T03:00:00Z");

    private static final Station DAEGOK = new Station("K322", "322", "대곡", 16, 16, false);
    private static final Station SUSAEK = new Station("K317", "317", "수색", 21, 21, true);
    private static final Station HONGIK = new Station("K314", "314", "홍대입구", 24, null, true);
    private static final Station SOGANG = new Station("K313", "313", "서강대", 25, null, true);
    private static final Station GONGDEOK = new Station("K312", "312", "공덕", 26, null, true);
    private static final Station MUNSAN = new Station("K335", "335", "문산", 4, 4, true);
    private static final Station YONGMUN = new Station("K137", "137", "용문", 55, null, true);

    private final FakePositions positions = new FakePositions();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final ApproachingTrainsQuery query =
            new ApproachingTrainsQuery(
                    new StationLine(
                            List.of(MUNSAN, DAEGOK, SUSAEK, HONGIK, SOGANG, GONGDEOK, YONGMUN)),
                    positions,
                    new MutableClock(NOW));

    @BeforeEach
    void captureLogs() {
        logs.start();
        ((Logger) LoggerFactory.getLogger(ApproachingTrainsQuery.class)).addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        ((Logger) LoggerFactory.getLogger(ApproachingTrainsQuery.class)).detachAppender(logs);
    }

    @Test
    void 가까운_열차부터_주고_거리가_같으면_최근에_본_열차가_먼저다() {
        // given
        positions.add("far", SUSAEK, YONGMUN, Duration.ofSeconds(10));
        positions.add("near-old", HONGIK, YONGMUN, Duration.ofSeconds(90));
        positions.add("near-new", HONGIK, YONGMUN, Duration.ofSeconds(30));
        positions.add("here", GONGDEOK, YONGMUN, Duration.ofSeconds(60));

        // when
        List<ApproachingTrain> trains = trainsAtGongdeok(LineDirection.YONGMUN);

        // then
        assertThat(trains)
                .extracting(train -> train.position().trainNo())
                .containsExactly("here", "near-new", "near-old", "far");
        assertThat(trains)
                .extracting(train -> train.approach().stopsAway())
                .containsExactly(0, 2, 2, 5);
    }

    @Test
    void 반대_방향_열차는_빠진다() {
        // given
        positions.add("to-munsan", YONGMUN, MUNSAN, Duration.ofSeconds(30));

        // when & then
        assertThat(trainsAtGongdeok(LineDirection.YONGMUN)).isEmpty();
        assertThat(trainsAtGongdeok(LineDirection.MUNSAN)).hasSize(1);
    }

    @Test
    void 마지막_위치가_20분을_넘은_열차는_빠진다() {
        // given
        positions.add("20분", SUSAEK, YONGMUN, Duration.ofMinutes(20));
        positions.add("20분 1초", HONGIK, YONGMUN, Duration.ofMinutes(20).plusSeconds(1));

        // when & then
        assertThat(trainNosAtGongdeok()).containsExactly("20분");
    }

    @Test
    void 요청한_역에_온_지_5분을_넘은_열차는_빠진다() {
        // given
        positions.add("5분", GONGDEOK, YONGMUN, Duration.ofMinutes(5));
        positions.add("5분 1초", GONGDEOK, YONGMUN, Duration.ofMinutes(5).plusSeconds(1));

        // when & then
        assertThat(trainNosAtGongdeok()).containsExactly("5분");
    }

    @Test
    void 최근_20분_안에_받은_위치만_읽는다() {
        // when
        trainsAtGongdeok(LineDirection.YONGMUN);

        // then
        assertThat(positions.readSince).isEqualTo(NOW.minus(Duration.ofMinutes(20)));
    }

    @Test
    void 위치를_볼_수_없는_역은_빈_목록을_준다() {
        // given
        positions.add("5101", MUNSAN, YONGMUN, Duration.ofSeconds(30));

        // when
        ApproachingTrains found = query.find(DAEGOK.code(), LineDirection.YONGMUN);

        // then
        assertThat(found.trains()).isEmpty();
        assertThat(found.station().observable()).isFalse();
    }

    @Test
    void 역_표에_없는_역의_열차만_빠지고_경고는_역마다_한_번_남는다() {
        // given
        Station unknown = new Station(null, "999", "새역", null, null, true);
        positions.add("unknown-current", unknown, YONGMUN, Duration.ofSeconds(30));
        positions.add("unknown-destination", HONGIK, unknown, Duration.ofSeconds(30));
        positions.add("known", HONGIK, YONGMUN, Duration.ofSeconds(30));

        // when
        List<String> first = trainNosAtGongdeok();
        List<String> second = trainNosAtGongdeok();

        // then
        assertThat(first).containsExactly("known").isEqualTo(second);
        assertThat(logs.list)
                .singleElement()
                .satisfies(log -> assertThat(log.getFormattedMessage()).contains("999", "새역"));
    }

    @Test
    void 수집_상태를_함께_준다() {
        // given
        positions.lastCollectedAt = NOW.minusSeconds(60);

        // when
        ApproachingTrains found = query.find(GONGDEOK.code(), LineDirection.YONGMUN);

        // then
        assertThat(found.collection())
                .isEqualTo(
                        new CollectionState(CollectionState.Status.OK, positions.lastCollectedAt));
    }

    @Test
    void 없는_역이면_STATION_NOT_FOUND다() {
        assertThatThrownBy(() -> query.find("K999", LineDirection.YONGMUN))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e ->
                                assertThat(e.getErrorCode())
                                        .isEqualTo(StationErrorCode.STATION_NOT_FOUND));
    }

    @Test
    void 끝_역에서_갈_수_없는_방면이면_INVALID_REQUEST다() {
        assertThatThrownBy(() -> query.find(YONGMUN.code(), LineDirection.YONGMUN))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e ->
                                assertThat(e.getErrorCode())
                                        .isEqualTo(CommonErrorCode.INVALID_REQUEST));
    }

    private List<ApproachingTrain> trainsAtGongdeok(LineDirection direction) {
        return query.find(GONGDEOK.code(), direction).trains();
    }

    private List<String> trainNosAtGongdeok() {
        return trainsAtGongdeok(LineDirection.YONGMUN).stream()
                .map(train -> train.position().trainNo())
                .toList();
    }

    private static final class FakePositions implements RecentPositions {
        private final List<PositionEvent> events = new ArrayList<>();
        private Instant lastCollectedAt;
        private Instant readSince;

        void add(String trainNo, Station current, Station destination, Duration age) {
            events.add(
                    new PositionEvent(
                            trainNo,
                            current.seoulId(),
                            current.name(),
                            TrainStatus.ARRIVED,
                            Direction.TOWARD_YONGMUN,
                            destination.seoulId(),
                            destination.name(),
                            false,
                            false,
                            NOW.minus(age)));
        }

        @Override
        public List<PositionEvent> latestPerTrain(Instant since) {
            readSince = since;
            return events;
        }

        @Override
        public Optional<Instant> lastCollectedAt() {
            return Optional.ofNullable(lastCollectedAt);
        }
    }
}
