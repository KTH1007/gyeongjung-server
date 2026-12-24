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

-- 종착역에 도착한 뒤 같은 날 다른 역에 다시 나온 번호.
-- 바로 다음 행만 보면, 종착역에서 행선지부터 바뀌고 출발한 열차를 놓친다.
WITH arrived AS (
    SELECT DATE(received_at + INTERVAL 5 HOUR) AS service_date,
           train_no,
           station_id,
           station_name     AS terminal,
           MIN(received_at) AS arrived_at
    FROM raw_position_event
    WHERE station_id = destination_id
      AND train_status = 1
    GROUP BY service_date, train_no, station_id, station_name
)
SELECT a.service_date,
       a.train_no,
       a.terminal,
       a.arrived_at + INTERVAL 9 HOUR                                         AS arrived_kst,
       COUNT(*)                                                               AS later_events,
       ROUND(TIMESTAMPDIFF(SECOND, a.arrived_at, MIN(e.received_at)) / 60, 1) AS gap_min
FROM arrived a
JOIN raw_position_event e
  ON e.train_no = a.train_no
 AND e.received_at > a.arrived_at
 AND DATE(e.received_at + INTERVAL 5 HOUR) = a.service_date
 AND e.station_id <> a.station_id
GROUP BY a.service_date, a.train_no, a.station_id, a.terminal, a.arrived_at
ORDER BY a.service_date, a.train_no;
