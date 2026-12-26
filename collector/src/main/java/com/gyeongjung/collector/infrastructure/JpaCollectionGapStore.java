package com.gyeongjung.collector.infrastructure;

import com.gyeongjung.collector.application.port.out.CollectionGapStore;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.support.TransactionOperations;

// 닫을 때 CollectionGapEntity.close의 규칙(두 번 닫기, 시작보다 이른 종료 거부)을 거치게 하려고 엔티티로 다룬다.
public class JpaCollectionGapStore implements CollectionGapStore {

    private static final String LATEST_OPEN =
            "select g from CollectionGapEntity g where g.endedAt is null order by g.startedAt desc";
    private static final String OPEN_STARTED_AT =
            "select g from CollectionGapEntity g where g.startedAt = :startedAt and g.endedAt is null";
    private static final String SAME_START =
            "select count(g) from CollectionGapEntity g where g.startedAt = :startedAt";
    // 장부는 하루에 한 행을 덮어쓴다. 기준 시각 뒤의 성공이 덮었으면 저장된 위치에서 찾는다.
    private static final String LAST_COLLECTED =
            """
            select max(at) from (
                select max(last_success_at) as at from api_call_ledger where last_success_at < :before
                union all
                select max(polled_at) from raw_position_event where polled_at < :before
            ) collected
            """;

    private final EntityManager entityManager;
    private final TransactionOperations transactions;

    public JpaCollectionGapStore(EntityManager entityManager, TransactionOperations transactions) {
        this.entityManager = entityManager;
        this.transactions = transactions;
    }

    @Override
    public void open(Instant startedAt, String reason) {
        CollectionGapEntity gap = new CollectionGapEntity(startedAt, reason);
        transactions.executeWithoutResult(status -> persistOnce(gap));
    }

    @Override
    public void recordClosed(Instant startedAt, Instant endedAt, String reason) {
        CollectionGapEntity gap = new CollectionGapEntity(startedAt, reason);
        gap.close(endedAt);
        transactions.executeWithoutResult(status -> {
            closeStartedAt(startedAt, endedAt);
            persistOnce(gap);
        });
    }

    // 시작 시각은 앱 시계(밀리초)나 DB에서 읽은 값이라 DATETIME(3)과 그대로 같다.
    @Override
    public void close(Instant startedAt, Instant endedAt) {
        transactions.executeWithoutResult(status -> closeStartedAt(startedAt, endedAt));
    }

    @Override
    public Optional<Instant> latestOpenStart() {
        List<CollectionGapEntity> latest =
                entityManager
                        .createQuery(LATEST_OPEN, CollectionGapEntity.class)
                        .setMaxResults(1)
                        .getResultList();
        if (latest.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(latest.getFirst().getStartedAt());
    }

    @Override
    public Optional<Instant> lastCollectedBefore(Instant before) {
        Object last =
                entityManager
                        .createNativeQuery(LAST_COLLECTED, Instant.class)
                        .setParameter("before", before)
                        .getSingleResult();
        return Optional.ofNullable((Instant) last);
    }

    // 갭은 수집 잠금을 쥔 worker의 폴링 스레드 하나만 써서, 확인과 저장 사이에 끼어들 곳이 없다.
    private void persistOnce(CollectionGapEntity gap) {
        Long recorded =
                entityManager
                        .createQuery(SAME_START, Long.class)
                        .setParameter("startedAt", gap.getStartedAt())
                        .getSingleResult();
        if (recorded == 0) {
            entityManager.persist(gap);
        }
    }

    private void closeStartedAt(Instant startedAt, Instant endedAt) {
        List<CollectionGapEntity> open =
                entityManager
                        .createQuery(OPEN_STARTED_AT, CollectionGapEntity.class)
                        .setParameter("startedAt", startedAt)
                        .getResultList();
        for (CollectionGapEntity gap : open) {
            gap.close(endedAt);
        }
    }
}
