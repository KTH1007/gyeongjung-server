-- 저장된 셔틀 시각은 홀짝이 실시간 위치와 반대다. 새로 받기 전에 그 시각으로 판정하지 않게 먼저 지운다.
DELETE FROM timetable WHERE train_no LIKE '26%';
