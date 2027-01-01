-- 열차가 역 하나를 지난 기록이다. 진입이나 도착 중 하나를 놓치는 일이 흔해서 시각은 둘 다 NULL일 수 있다.
-- service_date는 새벽 4시(KST)에 바뀌는 운행일이다. 00:30에 도착한 막차는 전날 기록이 된다.
CREATE TABLE passage (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    service_date DATE        NOT NULL,
    train_no     VARCHAR(8)  NOT NULL,
    station_code VARCHAR(8)  NOT NULL,
    entered_at   DATETIME(3) NULL,
    arrived_at   DATETIME(3) NULL,
    created_at   DATETIME(3) NOT NULL,
    updated_at   DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_passage_stop (service_date, train_no, station_code)
);
