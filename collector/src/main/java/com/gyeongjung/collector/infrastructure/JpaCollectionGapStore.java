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

    // 가장 최근에 열린 갭만 닫는다. 더 오래된 열린 행은 재시작 때 남은 것이라 시작 시 복구가 맡는다.
    @Override
    public void closeOpen(Instant endedAt) {
        transactions.executeWithoutResult(status -> closeLatestOpen(endedAt));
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

    private void closeLatestOpen(Instant endedAt) {
        List<CollectionGapEntity> latest =
                entityManager
                        .createQuery(LATEST_OPEN, CollectionGapEntity.class)
                        .setMaxResults(1)
                        .getResultList();
        if (latest.isEmpty()) {
            return;
        }
        latest.getFirst().close(endedAt);
    }
}
