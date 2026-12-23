-- 수집하지 않는 01:00~05:00이 열차 운행을 자르는지 본다. 하루는 KST 04:00에 바뀐다.
-- last_event가 01:00에 붙어 있으면 그 뒤에도 열차가 있었을 수 있다.
SELECT DATE(received_at + INTERVAL 5 HOUR)      AS service_date,
       TIME(MIN(received_at) + INTERVAL 9 HOUR) AS first_event,
       TIME(MIN(polled_at) + INTERVAL 9 HOUR)   AS first_polled,
       TIME(MAX(received_at) + INTERVAL 9 HOUR) AS last_event,
       TIME(MAX(polled_at) + INTERVAL 9 HOUR)   AS last_polled,
       COUNT(*)                                 AS events
FROM raw_position_event
GROUP BY service_date
ORDER BY service_date;

-- 00:30부터 01:00까지 새로 들어온 위치
SELECT polled_at + INTERVAL 9 HOUR AS polled_kst, received_at + INTERVAL 9 HOUR AS event_kst,
       train_no, station_name, destination_name, train_status, last_car
FROM raw_position_event
WHERE TIME(polled_at + INTERVAL 9 HOUR) BETWEEN '00:30:00' AND '01:05:00'
ORDER BY polled_at, train_no;
