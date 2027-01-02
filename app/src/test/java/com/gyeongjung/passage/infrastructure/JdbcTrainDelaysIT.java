package com.gyeongjung.passage.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.passage.Delay;
import com.gyeongjung.passage.DelayStatus;
import com.gyeongjung.passage.application.Passage;
import com.gyeongjung.schedule.ServiceCalendar;
import com.gyeongjung.shared.AppTimeZone;
import com.gyeongjung.shared.MySqlContainerSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JdbcTrainDelaysIT extends MySqlContainerSupport {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
    private static final Instant AT_1310 = AppTimeZone.parseKst("2026-12-30 13:10:00");
    private static final String GURI = "K123";
    private static final String DONONG = "K124";

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired ServiceCalendar calendar;

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from passage");
    }

    @Test
    void 가장_최근에_지난_역의_지연을_준다() {
        // given
        save(passed(DAY, "5153", GURI, AT_1310, 600), passed(DAY, "5153", DONONG, at(540), 180));
        save(passed(DAY, "5155", GURI, AT_1310, 30));

        // when
        Map<String, Delay> delays = delaysAt(AT_1310.plusSeconds(900), "5153", "5155");

        // then
        assertThat(delays)
                .isEqualTo(
                        Map.of(
                                "5153", new Delay(DelayStatus.DELAYED, 3),
                                "5155", new Delay(DelayStatus.ON_TIME, 0)));
    }

    @Test
    void 도착만_본_역도_지난_역으로_본다() {
        // given
        Instant arrived = at(300).plusSeconds(290);
        save(passed(DAY, "5153", GURI, AT_1310, 0));
        save(new Passage(DAY, "5153", DONONG, at(300), null, arrived));

        // when
        Map<String, Delay> delays = delaysAt(AT_1310.plusSeconds(600), "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("5153", new Delay(DelayStatus.DELAYED, 4)));
    }

    @Test
    void 앞_역의_도착이_다음_역의_진입보다_늦게_보여도_다음_역의_지연을_준다() {
        // given
        Instant entered = at(300);
        save(new Passage(DAY, "5153", GURI, AT_1310, null, entered.plusSeconds(1)));
        save(new Passage(DAY, "5153", DONONG, at(120), entered, null));

        // when
        Map<String, Delay> delays = delaysAt(AT_1310.plusSeconds(600), "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("5153", new Delay(DelayStatus.DELAYED, 3)));
    }

    @Test
    void 예정_시각이_없는_역은_건너뛰고_그_앞_역의_지연을_준다() {
        // given
        save(passed(DAY, "5153", GURI, AT_1310, 180));
        save(new Passage(DAY, "5153", DONONG, null, at(480), null));

        // when
        Map<String, Delay> delays = delaysAt(AT_1310.plusSeconds(600), "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("5153", new Delay(DelayStatus.DELAYED, 3)));
    }

    @Test
    void 비교할_역이_없으면_판정하지_않는다() {
        // given
        save(new Passage(DAY, "7101", GURI, null, AT_1310, null));

        // when
        Map<String, Delay> delays = delaysAt(AT_1310.plusSeconds(60), "7101", "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("7101", Delay.UNKNOWN, "5153", Delay.UNKNOWN));
    }

    @Test
    void 어제_다닌_같은_번호의_열차는_보지_않는다() {
        // given
        save(passed(DAY, "5153", GURI, AT_1310, 600));

        // when
        Map<String, Delay> delays = delaysAt(AppTimeZone.parseKst("2026-12-31 13:10:00"), "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("5153", Delay.UNKNOWN));
    }

    @Test
    void 자정이_지나도_전날_출발한_열차를_이어서_본다() {
        // given
        Instant scheduled = AppTimeZone.parseKst("2026-12-30 23:58:00");
        save(passed(DAY, "5153", GURI, scheduled, 180));

        // when
        Map<String, Delay> delays = delaysAt(AppTimeZone.parseKst("2026-12-31 00:05:00"), "5153");

        // then
        assertThat(delays).isEqualTo(Map.of("5153", new Delay(DelayStatus.DELAYED, 3)));
    }

    @Test
    void 열차를_주지_않으면_비어_있다() {
        // when & then
        assertThat(delaysAt(AT_1310)).isEmpty();
    }

    private static Instant at(int secondsAfter1310) {
        return AT_1310.plusSeconds(secondsAfter1310);
    }

    private static Passage passed(
            LocalDate day, String trainNo, String stationCode, Instant scheduled, int late) {
        return new Passage(day, trainNo, stationCode, scheduled, scheduled.plusSeconds(late), null);
    }

    private void save(Passage... passages) {
        new JdbcPassageStore(jdbcTemplate).merge(List.of(passages), AT_1310);
    }

    private Map<String, Delay> delaysAt(Instant now, String... trainNos) {
        return new JdbcTrainDelays(jdbcTemplate, calendar, Clock.fixed(now, ZoneOffset.UTC))
                .latest(List.of(trainNos));
    }
}
