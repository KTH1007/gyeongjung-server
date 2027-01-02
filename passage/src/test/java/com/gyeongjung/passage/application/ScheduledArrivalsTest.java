package com.gyeongjung.passage.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.schedule.ScheduledStop;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.schedule.TimetableKind;
import com.gyeongjung.schedule.TrainStop;
import com.gyeongjung.shared.AppTimeZone;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ScheduledArrivalsTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 28);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 12, 27);
    private static final Instant SEEN = Instant.parse("2026-12-28T00:00:00Z");
    private static final String GURI = "K123";

    private final Map<TrainStop, ScheduledStop> weekday = new HashMap<>();
    private final Map<TrainStop, ScheduledStop> holiday = new HashMap<>();
    private final ScheduledArrivals arrivals =
            new ScheduledArrivals(
                    new ServiceCalendar(date -> false),
                    (kind, trainNos) -> kind == TimetableKind.WEEKDAY ? weekday : holiday);

    @Test
    void 운행일마다_그날_쓰는_표의_도착_시각을_채운다() {
        // given
        weekday.put(new TrainStop("5153", GURI), arrivesAt(8, 10));
        holiday.put(new TrainStop("5153", GURI), arrivesAt(9, 30));

        // when
        List<Passage> filled =
                arrivals.fill(List.of(passage(SUNDAY, "5153"), passage(MONDAY, "5153")));

        // then
        assertThat(filled)
                .containsExactlyInAnyOrder(
                        scheduled(SUNDAY, "5153", "2026-12-27 09:30:00"),
                        scheduled(MONDAY, "5153", "2026-12-28 08:10:00"));
    }

    @Test
    void 자정을_넘겨_오는_열차는_다음_날_시각으로_채운다() {
        // given
        weekday.put(new TrainStop("5153", GURI), arrivesAt(0, 17));

        // when
        List<Passage> filled = arrivals.fill(List.of(passage(MONDAY, "5153")));

        // then
        assertThat(filled).containsExactly(scheduled(MONDAY, "5153", "2026-12-29 00:17:00"));
    }

    @Test
    void 시발역은_도착_시각이_없어_비워_둔다() {
        // given
        weekday.put(new TrainStop("5153", GURI), new ScheduledStop(null, 29_400));
        Passage passage = passage(MONDAY, "5153");

        // when & then
        assertThat(arrivals.fill(List.of(passage))).containsExactly(passage);
    }

    @Test
    void 시간표에_없는_열차는_비워_둔다() {
        // given
        Passage passage = passage(MONDAY, "5999");

        // when & then
        assertThat(arrivals.fill(List.of(passage))).containsExactly(passage);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2601", "7101"})
    void 임진강_셔틀과_일산행도_시간표와_맞춘다(String trainNo) {
        // given
        weekday.put(new TrainStop(trainNo, GURI), arrivesAt(8, 10));

        // when
        List<Passage> filled = arrivals.fill(List.of(passage(MONDAY, trainNo)));

        // then
        assertThat(filled).containsExactly(scheduled(MONDAY, trainNo, "2026-12-28 08:10:00"));
    }

    private static ScheduledStop arrivesAt(int hour, int minute) {
        return new ScheduledStop(
                ServiceCalendar.secondsOfServiceDay(LocalTime.of(hour, minute)), null);
    }

    private static Passage passage(LocalDate serviceDate, String trainNo) {
        return new Passage(serviceDate, trainNo, GURI, null, SEEN, null);
    }

    private static Passage scheduled(LocalDate serviceDate, String trainNo, String kst) {
        return new Passage(serviceDate, trainNo, GURI, AppTimeZone.parseKst(kst), SEEN, null);
    }
}
