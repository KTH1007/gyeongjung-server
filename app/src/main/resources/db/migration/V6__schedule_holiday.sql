-- manual이 TRUE인 행은 사람이 넣은 임시공휴일이다. 공휴일 배치는 이 행을 지우거나 고치지 않는다.
CREATE TABLE holiday (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    holiday_date DATE        NOT NULL,
    name         VARCHAR(64) NOT NULL,
    manual       BOOLEAN     NOT NULL,
    created_at   DATETIME(3) NOT NULL,
    updated_at   DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_holiday_date (holiday_date)
);
