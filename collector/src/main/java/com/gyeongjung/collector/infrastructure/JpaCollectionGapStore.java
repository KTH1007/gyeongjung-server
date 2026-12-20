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
    private static final String LAST_COLLECTED =
            "select max(e.polledAt) from RawPositionEventEntity e where e.polledAt < :before";

    private final EntityManager entityManager;
    private final TransactionOperations transactions;

    public JpaCollectionGapStore(EntityManager entityManager, TransactionOperations transactions) {
        this.entityManager = entityManager;
        this.transactions = transactions;
    }

    @Override
    public void open(Instant startedAt, String reason) {
        transactions.executeWithoutResult(
                status -> entityManager.persist(new CollectionGapEntity(startedAt, reason)));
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
        return Optional.ofNullable(
                entityManager
                        .createQuery(LAST_COLLECTED, Instant.class)
                        .setParameter("before", before)
                        .getSingleResult());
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
