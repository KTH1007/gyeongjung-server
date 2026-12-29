-- 시각은 운행일 0시부터 센 초다. 00:17은 24:17로 세어 87420이 된다.
-- 유니크 키가 (kind, station_code)로 시작해서 역 하나의 표를 통째로 바꿀 때도 이 인덱스를 쓴다.
CREATE TABLE timetable (
    id                BIGINT      NOT NULL AUTO_INCREMENT,
    kind              VARCHAR(16) NOT NULL,
    station_code      VARCHAR(8)  NOT NULL,
    train_no          VARCHAR(8)  NOT NULL,
    arrival_seconds   INT         NULL,
    departure_seconds INT         NULL,
    created_at        DATETIME(3) NOT NULL,
    updated_at        DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_timetable_stop (kind, station_code, train_no)
);
