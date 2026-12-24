-- 새 위치의 시각으로 수집 상태를 판단하면, 막차가 도착한 뒤에는 수집이 되고 있어도 멈춘 것으로 보인다.
-- MySQL은 DDL을 되돌리지 못한다. V4와 한 파일이면 사이에서 죽었을 때 다시 적용할 수 없어서 나눈다.
ALTER TABLE api_call_ledger ADD COLUMN last_success_at DATETIME(3) NULL;
