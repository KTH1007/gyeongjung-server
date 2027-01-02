-- 셔틀과 일산행이 서는 일곱 역은 30일을 기다리지 않고 worker가 켜질 때 다시 받게 한다.
DELETE FROM schedule_batch
WHERE name LIKE 'timetable:%'
  AND RIGHT(name, 4) IN ('K323', 'K324', 'K325', 'K326', 'K335', 'K336', 'K337');
