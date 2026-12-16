package com.gyeongjung.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TrainStatusTest {

    @Test
    void 코드_0은_진입이고_1은_도착이다() {
        // when
        Optional<TrainStatus> entering = TrainStatus.fromCode("0");
        Optional<TrainStatus> arrived = TrainStatus.fromCode("1");

        // then
        assertThat(entering).contains(TrainStatus.ENTERING);
        assertThat(arrived).contains(TrainStatus.ARRIVED);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"2", "3", " 1", "01", "x"})
    void 관측되지_않은_코드는_빈_값이다(String code) {
        // when
        Optional<TrainStatus> status = TrainStatus.fromCode(code);

        // then
        assertThat(status).isEmpty();
    }
}
