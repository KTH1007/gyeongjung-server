package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class CollectionGapTest {

    private static final Instant STARTED = Instant.parse("2026-12-18T14:00:00Z");

    @Test
    void 열린_갭을_닫으면_종료_시각이_기록된다() {
        // given
        CollectionGapEntity gap = new CollectionGapEntity(STARTED, "TRANSPORT");

        // when
        gap.close(STARTED.plusSeconds(400));

        // then
        assertThat(gap.getEndedAt()).isEqualTo(STARTED.plusSeconds(400));
    }

    @Test
    void 이미_닫힌_갭은_다시_닫지_못한다() {
        // given
        CollectionGapEntity gap = new CollectionGapEntity(STARTED, "TRANSPORT");
        gap.close(STARTED.plusSeconds(400));

        // when & then
        assertThatThrownBy(() -> gap.close(STARTED.plusSeconds(500)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(gap.getEndedAt()).isEqualTo(STARTED.plusSeconds(400));
    }

    @Test
    void 시작보다_이른_종료_시각은_거부한다() {
        // given
        CollectionGapEntity gap = new CollectionGapEntity(STARTED, "TRANSPORT");

        // when & then
        assertThatThrownBy(() -> gap.close(STARTED.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(gap.getEndedAt()).isNull();
    }
}
