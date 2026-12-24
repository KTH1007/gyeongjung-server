package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.application.port.out.PositionSource;
import com.gyeongjung.collector.application.port.out.PositionSourceException;
import com.gyeongjung.collector.infrastructure.ReplayPositionSource;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.transaction.support.TransactionOperations;

class CollectPositionsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final InMemoryPositionEventStore store = new InMemoryPositionEventStore();
    private final InMemoryApiCallLedger ledger = new InMemoryApiCallLedger();
    private final List<Object> published = new ArrayList<>();
    private final InMemoryPollMetrics metrics = new InMemoryPollMetrics();
    private final CollectPositionsUseCase useCase =
            useCaseWith(
                    new ReplayPositionSource(
                            new ClassPathResource("replay/seoul-position-2026-11-10.jsonl"),
                            CLOCK));

    @Test
    void 스냅샷_40개를_수집하면_고유_위치_396개를_저장한다() {
        // when
        int stored = collect(40);

        // then
        // 고유 (열차, 역, 상태)는 395개다. 같은 열차가 같은 역에서 수신 시각만 다르게 한 번 더 왔다.
        assertThat(stored).isEqualTo(396);
        assertThat(store.count()).isEqualTo(396);
    }

    @Test
    void 같은_스냅샷을_다시_수집하면_저장하지_않는다() {
        // given
        collect(40);

        // when
        int storedAgain = collect(40);

        // then
        assertThat(storedAgain).isZero();
        assertThat(store.count()).isEqualTo(396);
    }

    @Test
    void 새_위치가_있을_때만_PositionCollected를_발행한다() {
        // given
        collect(40);
        int firstRound = published.size();

        // when
        collect(40);

        // then
        assertThat(published)
                .allSatisfy(event -> assertThat(event).isInstanceOf(PositionCollected.class));
        assertThat(
                        published.stream()
                                .mapToInt(event -> ((PositionCollected) event).newEvents().size())
                                .sum())
                .isEqualTo(396);
        assertThat(published).hasSize(firstRound);
    }

    @Test
    void 수집_결과에_받은_수와_저장한_수와_버린_행_수를_담는다() {
        // when
        CollectResult result = useCase.collectOnce();

        // then
        assertThat(result).isEqualTo(new CollectResult(26, 26, 0, NOW));
        assertThat(((PositionCollected) published.getFirst()).polledAt()).isEqualTo(NOW);
    }

    @Test
    void 빈_스냅샷이면_저장도_발행도_하지_않는다() {
        // given
        CollectPositionsUseCase empty = useCaseWith(() -> new PositionSnapshot(NOW, List.of(), 0));

        // when
        CollectResult result = empty.collectOnce();

        // then
        assertThat(result).isEqualTo(new CollectResult(0, 0, 0, NOW));
        assertThat(store.count()).isZero();
        assertThat(published).isEmpty();
    }

    @Test
    void 위치를_받으면_결과와_응답_시각을_지표로_남긴다() {
        // when
        CollectResult result = useCase.collectOnce();

        // then
        assertThat(metrics.polled()).containsExactly(result);
        assertThat(metrics.lastFetchedAt()).isEqualTo(NOW);
        assertThat(metrics.failures()).isZero();
    }

    @Test
    void 빈_응답도_부른_결과로_남긴다() {
        // given
        CollectPositionsUseCase empty = useCaseWith(() -> new PositionSnapshot(NOW, List.of(), 0));

        // when
        empty.collectOnce();

        // then
        assertThat(metrics.polled()).containsExactly(new CollectResult(0, 0, 0, NOW));
    }

    @Test
    void 새_위치가_없어도_성공한_시각을_KST_날짜로_남긴다() {
        // given
        Instant beforeMidnight = Instant.parse("2026-12-16T14:59:59Z"); // KST 12-16 23:59:59
        Instant midnight = Instant.parse("2026-12-16T15:00:00Z"); // KST 12-17 00:00:00

        // when
        useCaseWith(() -> new PositionSnapshot(beforeMidnight, List.of(), 0)).collectOnce();
        useCaseWith(() -> new PositionSnapshot(midnight, List.of(), 0)).collectOnce();

        // then
        assertThat(ledger.successes())
                .containsOnly(
                        entry(LocalDate.of(2026, 12, 16), beforeMidnight),
                        entry(LocalDate.of(2026, 12, 17), midnight));
    }

    @Test
    void 서울_실패는_실패로_남기고_예외는_그대로_던진다() {
        // given
        CollectPositionsUseCase failing =
                useCaseWith(() -> {
                    throw PositionSourceException.transport("시간 초과", null);
                });

        // when & then
        assertThatThrownBy(failing::collectOnce).isInstanceOf(PositionSourceException.class);
        assertThat(metrics.failures()).isEqualTo(1);
        assertThat(metrics.polled()).isEmpty();
        assertThat(ledger.successes()).isEmpty();
    }

    @Test
    void 저장_실패도_실패로_남기고_예외는_그대로_던진다() {
        // given
        CollectPositionsUseCase failing =
                new CollectPositionsUseCase(
                        () -> new PositionSnapshot(NOW, List.of(), 0),
                        (events, polledAt) -> {
                            throw new IllegalStateException("DB 연결 실패");
                        },
                        ledger,
                        published::add,
                        TransactionOperations.withoutTransaction(),
                        metrics);

        // when & then
        assertThatThrownBy(failing::collectOnce).isInstanceOf(IllegalStateException.class);
        assertThat(metrics.failures()).isEqualTo(1);
        assertThat(metrics.polled()).isEmpty();
        assertThat(ledger.successes()).isEmpty();
    }

    private CollectPositionsUseCase useCaseWith(PositionSource source) {
        return new CollectPositionsUseCase(
                source,
                store,
                ledger,
                published::add,
                TransactionOperations.withoutTransaction(),
                metrics);
    }

    private int collect(int times) {
        return IntStream.range(0, times).map(i -> useCase.collectOnce().stored()).sum();
    }
}
