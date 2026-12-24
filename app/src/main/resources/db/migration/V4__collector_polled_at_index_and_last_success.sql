-- 최근 위치 조회와 재시작 때의 max(polled_at)이 테이블 전체를 훑지 않게 한다.
ALTER TABLE raw_position_event ADD INDEX idx_raw_position_event_polled_at (polled_at);

-- 새 위치의 시각으로 수집 상태를 판단하면, 막차가 도착한 뒤에는 수집이 되고 있어도 멈춘 것으로 보인다.
ALTER TABLE api_call_ledger ADD COLUMN last_success_at DATETIME(3) NULL;
