package com.gyeongjung.status.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.status.application.CollectionState.Status;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CollectionStateTest {

    @Test
    void 마지막_수집이_5분_안이면_OK다() {
        assertThat(statusAt("2026-12-24T12:00:00", "2026-12-24T11:55:00")).isEqualTo(Status.OK);
    }

    @Test
    void 마지막_수집이_5분을_넘으면_DELAYED다() {
        assertThat(statusAt("2026-12-24T12:00:00", "2026-12-24T11:54:59"))
                .isEqualTo(Status.DELAYED);
    }

    @Test
    void 수집하지_않는_새벽에는_CLOSED다() {
        assertThat(statusAt("2026-12-24T01:00:00", "2026-12-24T00:59:00")).isEqualTo(Status.CLOSED);
        assertThat(statusAt("2026-12-24T04:59:59", "2026-12-24T00:59:00")).isEqualTo(Status.CLOSED);
    }

    @Test
    void 첫_수집_직후에는_어젯밤_기록만_있어도_OK다() {
        assertThat(statusAt("2026-12-24T05:00:30", "2026-12-24T00:59:00")).isEqualTo(Status.OK);
    }

    @Test
    void 수집을_시작하고_5분이_지나도_새_기록이_없으면_DELAYED다() {
        assertThat(statusAt("2026-12-24T05:05:01", "2026-12-24T00:59:00"))
                .isEqualTo(Status.DELAYED);
    }

    @Test
    void 자정이_지나도_어제_시작한_수집으로_판단한다() {
        assertThat(statusAt("2026-12-24T00:30:00", "2026-12-24T00:29:00")).isEqualTo(Status.OK);
        assertThat(statusAt("2026-12-24T00:30:00", "2026-12-23T23:00:00"))
                .isEqualTo(Status.DELAYED);
    }

    @Test
    void 수집한_기록이_없으면_DELAYED이고_시각은_비어_있다() {
        // when
        CollectionState state = CollectionState.of(kst("2026-12-24T12:00:00"), Optional.empty());

        // then
        assertThat(state).isEqualTo(new CollectionState(Status.DELAYED, null));
    }

    private static Status statusAt(String now, String lastCollectedAt) {
        return CollectionState.of(kst(now), Optional.of(kst(lastCollectedAt))).status();
    }

    private static Instant kst(String text) {
        return LocalDateTime.parse(text).atZone(ZoneId.of("Asia/Seoul")).toInstant();
    }
}
