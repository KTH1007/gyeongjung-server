-- 배치마다 한 행이고, 기한이 지났는지를 마지막 성공 시각으로 판단한다.
CREATE TABLE schedule_batch (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    name            VARCHAR(32) NOT NULL,
    last_success_at DATETIME(3) NOT NULL,
    created_at      DATETIME(3) NOT NULL,
    updated_at      DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_batch_name (name)
);
