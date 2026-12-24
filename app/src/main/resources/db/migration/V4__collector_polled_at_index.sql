-- 최근 위치 조회와 재시작 때의 max(polled_at)이 테이블 전체를 훑지 않게 한다.
ALTER TABLE raw_position_event ADD INDEX idx_raw_position_event_polled_at (polled_at);
