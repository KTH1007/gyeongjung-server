package com.gyeongjung.collector;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class DirectionTest {

    @Test
    void 코드_0은_문산_방면이고_1은_용문_방면이다() {
        // when
        Optional<Direction> towardMunsan = Direction.fromCode("0");
        Optional<Direction> towardYongmun = Direction.fromCode("1");

        // then
        assertThat(towardMunsan).contains(Direction.TOWARD_MUNSAN);
        assertThat(towardYongmun).contains(Direction.TOWARD_YONGMUN);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"2", " 0", "00", "x"})
    void 정의되지_않은_코드는_빈_값이다(String code) {
        // when
        Optional<Direction> direction = Direction.fromCode(code);

        // then
        assertThat(direction).isEmpty();
    }
}
