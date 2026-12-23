-- 같은 열차번호가 하루에 두 번 쓰이는지 본다. 하루는 KST 04:00에 바뀐다(UTC + 5시간의 날짜).

-- 하루 안에 두 방향으로 나온 번호.
-- 문산에서 용산으로 가는 5301, 5303은 효창공원앞부터 서울 API의 방향값만 바뀐다(되돌아가는 것이 아니다).
SELECT DATE(received_at + INTERVAL 5 HOUR) AS service_date,
       train_no,
       SUM(direction = 0)                  AS toward_munsan,
       SUM(direction = 1)                  AS toward_yongmun
FROM raw_position_event
GROUP BY service_date, train_no
HAVING COUNT(DISTINCT direction) > 1
ORDER BY service_date, train_no;

-- 종착역에 도착한 뒤 같은 날 다른 역에 다시 나온 번호
WITH ordered AS (
    SELECT DATE(received_at + INTERVAL 5 HOUR) AS service_date,
           train_no,
           station_id,
           station_name,
           destination_id,
           train_status,
           received_at,
           LEAD(station_id) OVER w   AS next_station_id,
           LEAD(station_name) OVER w AS next_station,
           LEAD(received_at) OVER w  AS next_received_at
    FROM raw_position_event
    WINDOW w AS (PARTITION BY DATE(received_at + INTERVAL 5 HOUR), train_no ORDER BY received_at, id)
)
SELECT service_date,
       train_no,
       station_name                                                      AS terminal,
       next_station,
       received_at + INTERVAL 9 HOUR                                     AS arrived_kst,
       ROUND(TIMESTAMPDIFF(SECOND, received_at, next_received_at) / 60, 1) AS gap_min
FROM ordered
WHERE station_id = destination_id
  AND train_status = 1
  AND next_station_id <> station_id
ORDER BY service_date, train_no;
