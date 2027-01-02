-- 기록할 때의 도착 예정 시각이다. 나중에 시간표가 바뀌어도 그날의 판정이 그대로 남는다.
-- NULL이면 판정하지 않는다. 시간표에 없는 열차와 시발역이 그렇다.
ALTER TABLE passage ADD COLUMN scheduled_at DATETIME(3) NULL AFTER station_code;
