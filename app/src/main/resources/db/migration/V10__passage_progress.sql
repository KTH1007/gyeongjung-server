-- 원본 위치(raw_position_event)를 어디까지 통과 기록으로 옮겼는지 적는다. 늘 id가 1인 한 행만 쓴다.
-- 행이 없으면 처음부터 처리한다.
CREATE TABLE passage_progress (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    last_event_id BIGINT      NOT NULL,
    created_at    DATETIME(3) NOT NULL,
    updated_at    DATETIME(3) NOT NULL,
    PRIMARY KEY (id)
);
