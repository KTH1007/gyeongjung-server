package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.gyeongjung.collector.Direction;
import com.gyeongjung.collector.PositionEvent;
import com.gyeongjung.collector.TrainStatus;
import com.gyeongjung.shared.MySqlContainerSupport;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = "logging.file.name=build/test-logs/gyeongjung.log")
class JpaCollectionGapStoreIT extends MySqlContainerSupport {

    private static final Instant TEN = Instant.parse("2026-12-18T01:00:00Z"); // KST 10:00

    @Autowired EntityManager entityManager;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbcTemplate;

    private JpaCollectionGapStore store;

    @BeforeEach
    void setUp() {
        store = new JpaCollectionGapStore(entityManager, transactions);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("delete from collection_gap");
        jdbcTemplate.update("delete from raw_position_event");
    }

    @Test
    void 갭을_열면_종료_시각이_빈_행이_생긴다() {
        // when
        store.open(TEN, "TRANSPORT");

        // then
        assertThat(gaps())
                .singleElement()
                .satisfies(gap -> {
                    assertThat(gap.getStartedAt()).isEqualTo(TEN);
                    assertThat(gap.getReason()).isEqualTo("TRANSPORT");
                    assertThat(gap.getEndedAt()).isNull();
                });
    }

    @Test
    void 열린_갭을_닫으면_종료_시각이_채워진다() {
        // given
        store.open(TEN, "TRANSPORT");

        // when
        store.close(TEN, TEN.plusSeconds(540));

        // then
        assertThat(gaps())
                .singleElement()
                .satisfies(gap -> assertThat(gap.getEndedAt()).isEqualTo(TEN.plusSeconds(540)));
    }

    @Test
    void 밀리초까지_같은_시작_시각으로_찾아_닫는다() {
        // given
        store.open(TEN.plusMillis(123), "TRANSPORT");

        // when
        store.close(TEN.plusMillis(123), TEN.plusSeconds(540));

        // then
        assertThat(gaps())
                .singleElement()
                .satisfies(gap -> assertThat(gap.getEndedAt()).isEqualTo(TEN.plusSeconds(540)));
    }

    @Test
    void 이미_닫힌_갭을_다시_닫으면_아무것도_바꾸지_않는다() {
        // given
        store.open(TEN, "TRANSPORT");
        store.close(TEN, TEN.plusSeconds(540));

        // when
        store.close(TEN, TEN.plusSeconds(900));

        // then
        assertThat(gaps())
                .singleElement()
                .satisfies(gap -> assertThat(gap.getEndedAt()).isEqualTo(TEN.plusSeconds(540)));
    }

    @Test
    void 열린_갭이_여럿이면_시작_시각이_같은_것만_닫는다() {
        // given
        store.open(TEN.minusSeconds(3600), "TRANSPORT");
        store.open(TEN, "API_ERROR");

        // when
        store.close(TEN.minusSeconds(3600), TEN.minusSeconds(3000));

        // then
        assertThat(gaps())
                .extracting(CollectionGapEntity::getStartedAt, CollectionGapEntity::getEndedAt)
                .containsExactlyInAnyOrder(
                        tuple(TEN.minusSeconds(3600), TEN.minusSeconds(3000)), tuple(TEN, null));
    }

    @Test
    void 열린_갭_중_가장_최근_것의_시작을_돌려준다() {
        // given
        store.open(TEN.minusSeconds(3600), "TRANSPORT");
        store.open(TEN, "API_ERROR");

        // when & then
        assertThat(store.latestOpenStart()).contains(TEN);
    }

    @Test
    void 닫힌_갭만_있으면_열린_갭이_없다() {
        // given
        store.open(TEN, "TRANSPORT");
        store.close(TEN, TEN.plusSeconds(540));

        // when & then
        assertThat(store.latestOpenStart()).isEmpty();
    }

    @Test
    void 마지막_수집_시각은_기준_전에_저장된_위치의_가장_늦은_수집_시각이다() {
        // given
        JdbcPositionEventStore positions = new JdbcPositionEventStore(jdbcTemplate);
        positions.saveNewOnly(List.of(position("1001")), TEN);
        positions.saveNewOnly(List.of(position("1002")), TEN.plusSeconds(90));

        // when & then
        assertThat(store.lastCollectedBefore(TEN.plusSeconds(180))).contains(TEN.plusSeconds(90));
    }

    @Test
    void 기준_시각_이후에_수집한_위치는_보지_않는다() {
        // given
        JdbcPositionEventStore positions = new JdbcPositionEventStore(jdbcTemplate);
        positions.saveNewOnly(List.of(position("1001")), TEN);
        positions.saveNewOnly(List.of(position("1002")), TEN.plusSeconds(90));

        // when & then
        assertThat(store.lastCollectedBefore(TEN.plusSeconds(90))).contains(TEN);
    }

    @Test
    void 저장된_위치가_없으면_마지막_수집_시각이_없다() {
        // when & then
        assertThat(store.lastCollectedBefore(TEN)).isEmpty();
    }

    private static PositionEvent position(String trainNo) {
        return new PositionEvent(
                trainNo,
                "1063075826",
                "효창공원앞",
                TrainStatus.ARRIVED,
                Direction.TOWARD_MUNSAN,
                "1063075335",
                "문산",
                false,
                false,
                TEN);
    }

    private List<CollectionGapEntity> gaps() {
        return entityManager
                .createQuery("select g from CollectionGapEntity g", CollectionGapEntity.class)
                .getResultList();
    }
}
