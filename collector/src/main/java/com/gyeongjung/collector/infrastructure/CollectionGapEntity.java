package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.shared.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "collection_gap")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class CollectionGapEntity extends BaseEntity {

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "reason", nullable = false, length = 64)
    private String reason;

    CollectionGapEntity(Instant startedAt, String reason) {
        this.startedAt = startedAt;
        this.reason = reason;
    }

    // 열림 -> 닫힘 한 번뿐이다. 두 번 닫으면 처음 끝난 시각이 덮여 갭 길이가 틀어진다.
    void close(Instant endedAt) {
        if (this.endedAt != null) {
            throw new IllegalStateException("이미 닫힌 갭이다");
        }
        if (endedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("종료 시각이 시작 시각보다 이르다");
        }
        this.endedAt = endedAt;
    }
}
