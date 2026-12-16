package com.gyeongjung.collector.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gyeongjung.collector.application.port.out.PositionSnapshot;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;

class ReplayPositionSourceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir Path dir;

    @Test
    void 파일의_첫_스냅샷부터_순서대로_돌려준다() {
        // given
        ReplayPositionSource source = new ReplayPositionSource(recording(), CLOCK);

        // when
        PositionSnapshot first = source.fetch();

        // then
        assertThat(first.fetchedAt()).isEqualTo(NOW);
        assertThat(first.events()).hasSize(26);
        assertThat(first.events().getFirst().trainNo()).isEqualTo("5152");
        assertThat(first.events().getFirst().stationName()).isEqualTo("효창공원앞");
        assertThat(first.skippedRows()).isZero();
    }

    @Test
    void 끝까지_읽으면_처음부터_다시_돈다() {
        // given
        ReplayPositionSource source = new ReplayPositionSource(recording(), CLOCK);
        PositionSnapshot first = source.fetch();
        IntStream.range(1, 40).forEach(i -> source.fetch());

        // when
        PositionSnapshot again = source.fetch();

        // then
        assertThat(again.events()).isEqualTo(first.events());
    }

    @Test
    void 스냅샷_40개의_고유_위치는_396개다() {
        // given
        ReplayPositionSource source = new ReplayPositionSource(recording(), CLOCK);

        // when
        Set<List<Object>> keys = new HashSet<>();
        IntStream.range(0, 40)
                .forEach(i ->
                        source.fetch()
                                .events()
                                .forEach(e ->
                                        keys.add(
                                                List.of(
                                                        e.trainNo(),
                                                        e.stationId(),
                                                        e.status(),
                                                        e.receivedAt()))));

        // then
        // 행은 905개지만 같은 위치가 여러 스냅샷에 반복해 나온다.
        assertThat(keys).hasSize(396);
    }

    @Test
    void 해석할_수_없는_행은_건너뛴_수로_센다() throws IOException {
        // given
        Path file = dir.resolve("one.jsonl");
        Files.writeString(file, "{\"rows\": [{\"trainNo\": \"5152\"}]}\n");
        ReplayPositionSource source = new ReplayPositionSource(new FileSystemResource(file), CLOCK);

        // when
        PositionSnapshot snapshot = source.fetch();

        // then
        assertThat(snapshot.events()).isEmpty();
        assertThat(snapshot.skippedRows()).isEqualTo(1);
    }

    @Test
    void 파일이_없으면_만들_때_실패한다() {
        // when & then
        assertThatThrownBy(() ->
                        new ReplayPositionSource(
                                new FileSystemResource(dir.resolve("none.jsonl")), CLOCK))
                .isInstanceOf(UncheckedIOException.class);
    }

    private static Resource recording() {
        return new ClassPathResource("replay/seoul-position-2026-11-10.jsonl");
    }
}
