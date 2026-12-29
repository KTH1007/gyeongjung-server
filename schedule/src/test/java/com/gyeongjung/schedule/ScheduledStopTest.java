package com.gyeongjung.schedule;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ScheduledStopTest {

    @Test
    void 도착과_출발이_모두_없으면_만들_수_없다() {
        assertThatThrownBy(() -> new ScheduledStop(null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
