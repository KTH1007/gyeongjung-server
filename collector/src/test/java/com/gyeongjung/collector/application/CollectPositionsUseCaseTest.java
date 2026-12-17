package com.gyeongjung.collector.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.gyeongjung.collector.PositionCollected;
import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import com.gyeongjung.collector.infrastructure.ReplayPositionSource;
import java.time.Clock;
import java.time.Instant;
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
    private final List<Object> published = new ArrayList<>();
    private final CollectPositionsUseCase useCase =
            new CollectPositionsUseCase(
                    new ReplayPositionSource(
                            new ClassPathResource("replay/seoul-position-2026-11-10.jsonl"), CLOCK),
                    store,
                    published::add,
                    TransactionOperations.withoutTransaction());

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
        assertThat(result).isEqualTo(new CollectResult(26, 26, 0));
        assertThat(((PositionCollected) published.getFirst()).polledAt()).isEqualTo(NOW);
    }

    @Test
    void 빈_스냅샷이면_저장도_발행도_하지_않는다() {
        // given
        CollectPositionsUseCase empty =
                new CollectPositionsUseCase(
                        () -> new PositionSnapshot(NOW, List.of(), 0),
                        store,
                        published::add,
                        TransactionOperations.withoutTransaction());

        // when
        CollectResult result = empty.collectOnce();

        // then
        assertThat(result).isEqualTo(new CollectResult(0, 0, 0));
        assertThat(store.count()).isZero();
        assertThat(published).isEmpty();
    }

    private int collect(int times) {
        return IntStream.range(0, times).map(i -> useCase.collectOnce().stored()).sum();
    }
}
