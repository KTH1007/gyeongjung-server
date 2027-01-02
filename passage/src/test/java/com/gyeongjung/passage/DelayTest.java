package com.gyeongjung.passage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DelayTest {

    private static final Instant SCHEDULED = Instant.parse("2027-01-04T00:00:00Z");

    @ParameterizedTest
    @CsvSource({
        "0, ON_TIME, 0",
        "119, ON_TIME, 1",
        "120, DELAYED, 2",
        "299, DELAYED, 4",
        "3600, DELAYED, 60"
    })
    void 시간표보다_2분_이상_늦게_진입하면_지연이다(int secondsLate, DelayStatus status, int minutes) {
        // when
        Delay delay = Delay.of(SCHEDULED, SCHEDULED.plusSeconds(secondsLate), null);

        // then
        assertThat(delay).isEqualTo(new Delay(status, minutes));
    }

    @Test
    void 시간표보다_이르면_정상이고_0분이다() {
        // when
        Delay delay = Delay.of(SCHEDULED, SCHEDULED.minusSeconds(150), null);

        // then
        assertThat(delay).isEqualTo(new Delay(DelayStatus.ON_TIME, 0));
    }

    @ParameterizedTest
    @CsvSource({"169, ON_TIME, 1", "170, DELAYED, 2"})
    void 도착만_봤으면_50초를_빼고_비교한다(int secondsLate, DelayStatus status, int minutes) {
        // when
        Delay delay = Delay.of(SCHEDULED, null, SCHEDULED.plusSeconds(secondsLate));

        // then
        assertThat(delay).isEqualTo(new Delay(status, minutes));
    }

    @Test
    void 진입과_도착을_모두_봤으면_진입으로_비교한다() {
        // when
        Delay delay = Delay.of(SCHEDULED, SCHEDULED.plusSeconds(100), SCHEDULED.plusSeconds(200));

        // then
        assertThat(delay).isEqualTo(new Delay(DelayStatus.ON_TIME, 1));
    }

    @Test
    void 도착이_진입보다_먼저_기록됐으면_도착에서_50초를_뺀다() {
        // when
        Delay delay = Delay.of(SCHEDULED, SCHEDULED.plusSeconds(200), SCHEDULED.plusSeconds(120));

        // then
        assertThat(delay).isEqualTo(new Delay(DelayStatus.ON_TIME, 1));
    }

    @Test
    void 예정_시각이_없으면_판정하지_않는다() {
        // when
        Delay delay = Delay.of(null, SCHEDULED, SCHEDULED.plusSeconds(60));

        // then
        assertThat(delay).isEqualTo(Delay.UNKNOWN);
    }
}
