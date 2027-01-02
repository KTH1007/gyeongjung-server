# 알림 대응 문서 (runbook)

알림이 왔을 때 무엇을 보고 어떻게 조치하는지 적는다. 명령은 서버의 저장소 폴더(`/opt/gyeongjung`)에서 실행한다. **서버에서는 `docker compose`를 배포 사용자 권한으로 돌린다**(`sudo -H -u gyeongjung-deploy docker compose -p gyeongjung ...`). `docker compose` 플러그인이 배포 사용자 홈에만 있고 `.env`도 배포 사용자 소유라서 관리 계정에서는 그대로 실행되지 않는다(`docs/deploy.md` 2절과 7절). 아래의 `docker compose ...` 명령은 모두 이 접두를 붙여 실행한다. 여기 적은 명령은 로컬에서 직접 실행해 확인했다. 서버에서 실제로 돌려 확인한 것은 인증서와 갱신 컨테이너 쪽(`logs`, `exec certbot-renew certbot certificates`, `certbot renew --dry-run`과 `--force-renewal`, `certbot delete`), `up -d --no-deps --force-recreate prometheus`와 `grafana`, 엄격한 스모크(`ops/smoke.sh`)이고 나머지는 서버에서 확인하지 못했다. 알림을 새로 만드는 이슈(#10, #12, #31)는 자기 알림 섹션을 이 문서에 추가한다.

## 먼저 볼 곳
- Grafana(`http://localhost:3000`, 서버에서는 SSH 터널)의 대시보드 **수집기**(열차 위치를 받고 있는지)와 **JVM과 호스트 개요**
- 서비스 상태: `docker compose ps`
- 로그: `docker compose logs --tail 200 <서비스>`
- 메모리: `docker stats --no-stream`

## 대시보드와 알림 폴더 읽는 법
| 이름 | 정체 | 보여주는 것 |
|---|---|---|
| 알림 폴더 `운영` | 알림 규칙을 모은 폴더(Alerting → Alert rules). 대시보드 폴더가 아니라서 Dashboards에서는 비어 있는 것이 정상 | 규칙 12개의 상태(정상이면 Normal) |
| 대시보드 `수집기` | 폴더 없이(General) 있다. 30초마다 갱신, 기본 최근 6시간 | 아래 "수집기 대시보드" |
| 대시보드 `JVM과 호스트 개요` | 폴더 없이(General) 있다. 30초마다 갱신, 기본 최근 3시간 | 아래 |
- **JVM(앱 지표)**: 위쪽 "프로세스" 목록에서 고른 worker나 api 하나의 값이다. 처음에는 worker가 보이고, 알림에 적힌 주소(`172.x.x.x:8081`)를 고르면 그 api가 보인다. api는 배포할 때마다 주소가 바뀐다. 가동 시간, 힙 사용률, DB 연결(사용 중), 힙 메모리, 비힙 메모리, GC 일시정지, 스레드, 프로세스 CPU, DB 커넥션 풀.
- **호스트(서버 전체, 같은 서버의 다른 서비스 포함)**: 호스트 디스크 여유(%), 호스트 메모리. 메모리의 "가용"은 사용 가능한 양이고 `free -h`의 `available`과 같은 값이다(사용 중이 아니다).
- **타깃 상태**: Prometheus가 worker, api(2개), node, prometheus와 blackbox(이름이 `-probe`나 `tls-expiry`로 끝나는 것)를 수집하는지(1이 정상). `mysql-probe`가 1인 것은 blackbox가 응답한다는 뜻이고 MySQL이 살아 있다는 뜻이 아니다.
- **대시보드에 없는 것**: 컨테이너별 메모리와 재시작, nginx와 MySQL 지표, 백업 경과 시간 패널. 컨테이너가 메모리 한도에 닿았는지는 서버에서 `docker stats --no-stream`, 재시작 횟수는 `docker inspect -f '{{.RestartCount}}' <컨테이너>`, 지난 강제 종료(OOM)는 관리자 계정에서 `sudo dmesg -T | grep 'Memory cgroup out of memory'`로 본다(커널 시각이 몇 분 어긋날 수 있으니 재시작 시각과 맞춰 본다). `docker events`는 최근 256개만 기억하고 헬스체크 이벤트가 몇 분 만에 밀어내서 지난 OOM을 찾는 데는 쓸 수 없다.

### 수집기 대시보드 (#12)
| 패널 | 정상 | 이상할 때 |
|---|---|---|
| 마지막 성공 후 경과 | 90초 안팎까지 오르다 0으로 돌아온다 | 120초부터 주황(한 번 이상 실패), 300초부터 빨강(수집 끊김 알림 기준) |
| 오늘 호출 수 | 하루가 끝날 때 약 920 | 935부터 주황. 950이면 KST 자정까지 부르지 않는다 |
| 결과별 분당 호출 | `success`만 0.6~1.1 | `failure`가 오르면 아래 "수집 끊김"의 로그 명령으로 원인을 본다. `no_data`는 응답은 왔지만 위치가 없는 것이다 |
| 분당 새 위치와 버린 행 | 버린 행 0 | 버린 행이 계속 오르면 서울 응답 형식이 바뀌었을 수 있다 |

01:00~05:00에는 수집하지 않아서 경과 시간 자리에 "성공 기록 없음 (밤이면 정상)"이 색 없이 나온다. 운행 시간에 이 글자가 보이면 worker가 꺼졌거나 다시 뜬 뒤 아직 한 번도 성공하지 못한 것이다.

## 수집기 SLI와 SLO (#11, #15)
| SLI | 뜻 | 목표(SLO) | 허용하는 양 | 실측 | 보는 곳 |
|---|---|---|---|---|---|
| 신선도 | 운행 시간 중 마지막 성공 뒤 120초 미만인 비율 | 하루 99% | 하루 12분 | 99.91% | 아래 식 1 |
| 폴링 성공률 | 서울을 부른 것 중 응답을 받은 비율(`no_data` 포함) | 하루 99% | 920회 중 실패 9회 | 가장 낮은 날 99.78% | 아래 식 2 |
| 수집 가동률 | 운행 시간 중 5분 넘는 끊김을 뺀 비율 | 30일 99.5% | 30일에 3시간 | 끊김 0건 | 아래 식 3 |

실측은 2026-12-19~23이다(신선도는 마지막 24시간). 5일치로 정한 값이라 2027-01-23쯤 한 달치로 다시 본다. SLO용 알림은 따로 없고 2주마다 본다(Prometheus가 지표를 15일만 보관한다). 바로 알아야 하는 것은 "수집 끊김"과 "폴링 멈춤" 알림이 맡는다.

```promql
# 1. 신선도 (hour()는 UTC라서 KST 05:00~01:00이 20:00~16:00이다)
avg_over_time(((time() - collector_last_success_timestamp_seconds < bool 120) and on() (hour() < 16 or hour() >= 20))[1d:1m])

# 2. 폴링 성공률
sum(increase(collector_poll_total{result=~"success|no_data"}[1d])) / sum(increase(collector_poll_total[1d]))
```

```sql
-- 3. 최근 30일 수집 가동률(%). 하루 운행은 20시간이고, 끊김은 01:00에 닫혀 밤이 들어가지 않는다.
-- 아직 닫히지 않은 끊김은 빼고 open_gaps로 따로 센다.
WITH period AS (SELECT UTC_TIMESTAMP(3) - INTERVAL 30 DAY AS since)
SELECT COUNT(g.id)                          AS gaps,
       COALESCE(SUM(g.id IS NOT NULL AND g.ended_at IS NULL), 0) AS open_gaps,
       ROUND(100 - 100 * COALESCE(SUM(TIMESTAMPDIFF(SECOND, GREATEST(g.started_at, p.since), g.ended_at)), 0)
             / (30 * 20 * 3600), 3)         AS uptime_percent
FROM period p
LEFT JOIN collection_gap g ON g.ended_at > p.since OR g.ended_at IS NULL;
```

- 간격이 가장 길 때 90초라서, 한 번만 실패해도 120초를 넘는다.
- worker가 꺼져 있으면 지표가 없어 1과 2에 잡히지 않는다. 꺼진 시간은 끊김 합계로 본다.
- 끊김은 worker가 다시 떠야 기록된다. 그래서 3은 수집이 돌고 있고 `open_gaps`가 0일 때만 확정된 값이다. worker 로그에 `꺼져 있던 동안의 끊김을 세지 못했다`가 계속 나오면 아직 기록되지 않은 끊김이 있으니 확정하지 않는다.
- 재시작한 뒤 첫 성공 전에는 값이 NaN이고, 식 1은 이 구간을 신선하지 않은 시간으로 센다.
- 하루 예산을 다 써서 부르지 않은 차례는 2에 들어가지 않는다. 1과 끊김 합계에는 잡힌다.
- 수집한 지 30일이 되기 전(2027-01-17까지)에는 3이 실제보다 높게 나온다.

## 데이터 보관
- `raw_position_event`는 5년치를 보관한다. 지우는 작업은 아직 없고, 첫 데이터가 5년이 되는 2031년 12월 전에 만든다. 지난 위치는 서울 API에서 다시 받을 수 없다. 5일치 60,895행이 12.5MB(데이터 5.5MB, 인덱스 7.0MB)라 1년에 약 1GB로 추정한다.
- `passage`(역 통과 기록)도 5년치를 보관한다. 원본 2주치 178,132행이 통과 110,352행, 14.0MB가 되어 1년에 약 0.4GB로 추정한다.
- 다시 정할 때: `raw_position_event`가 5GB를 넘거나 `disk-low` 알림이 왔는데 이미지 정리로 풀리지 않을 때.
- 하루에 여러 번 도는 조회는 만들기 전에 `EXPLAIN`을 본다. `docs/analysis`의 조회는 테이블 전체를 읽으므로 가끔 손으로만 돌린다.

## 알림별 대응

### JVM 힙 사용률 85% 초과 (`jvm-heap-high`, 5분 지속)
- **의미**: worker나 api 하나의 JVM 힙이 한도의 85%를 5분 넘게 쓴다. 어느 것인지는 요약의 이름과 주소로 안다. 메모리 누수나 처리량 폭주일 수 있다.
- **먼저 볼 것**: 대시보드의 "프로세스"에서 그 주소를 고르고 "힙 사용률", "힙 메모리", "GC 일시정지". `docker stats --no-stream`, `docker compose logs --tail 200 <worker 또는 api>`
- **조치**: 급하면 worker는 `docker compose restart worker`로 풀 수 있다. api는 `docker compose restart api`가 2개를 함께 내리므로 `docker restart -t 40 <컨테이너>`로 하나씩 하고, healthy가 된 뒤에 다음 것을 한다. 반복되면 로그에서 원인을 찾고 메모리 한도를 조정한다.

### 앱 프로세스 재시작 (`process-restarted`)
- **의미**: 최근 10분 안에 worker가 다시 시작했거나(배포 또는 크래시) api가 같은 주소에서 2번 이상 바뀌었다. 배포로 새로 뜬 api가 옛 주소를 물려받으면 1번 재시작한 것으로 보여서 api는 2번부터 알린다. 그래서 **api가 한 번 죽었다가 바로 살아난 것은 알림이 오지 않는다.**
- **먼저 볼 것**: `docker inspect -f '{{.Name}} OOMKilled={{.State.OOMKilled}} 재시작={{.RestartCount}}' $(docker compose ps -a -q worker api)`, `docker compose logs --tail 200 <worker 또는 api>`. 직전에 배포했다면 정상이다.
- **조치**: `OOMKilled=true`면 메모리 한도 문제이고, 예외 로그가 있으면 앱 버그다. 같은 알림이 반복되면 원인을 조사한다.

### 타깃 다운 (`target-down`, 2분 지속)
- **의미**: Prometheus가 알림의 `job` 대상에서 지표를 못 가져온다. api는 여기에 나오지 않고 아래 "api 부족"이 맡는다. `job`이 `mysql-probe`, `nginx-probe`, `tls-expiry`, `edge-tls-expiry`이면 MySQL이나 nginx가 아니라 이들을 대신 확인하는 `blackbox`가 멈춘 것이고, 그동안은 MySQL과 nginx가 멈춰도 알림이 오지 않는다.
- **먼저 볼 것**: 대시보드의 "타깃 상태", `docker compose ps`, `docker compose logs --tail 100 <서비스>`
- **조치**: 죽었으면 `docker compose start <서비스>`로 기존 컨테이너를 같은 이미지 그대로 다시 켠다. worker라면 DB가 살아 있는지도 본다. 컨테이너가 없어졌으면, 이미지가 고정인 서비스(prometheus, blackbox 등)는 `docker compose up -d <서비스>`로 되지만 worker와 backup은 이미지를 지정하지 않고 손으로 `up -d` 하지 않는다. `APP_IMAGE`와 `BACKUP_IMAGE`가 없으면 compose가 서버에서 이미지를 빌드해 컨테이너를 바꾼다(아래 "설정 변경이 장애를 냈을 때"와 같은 이유, 로컬에서 확인). worker가 없어졌으면 deploy 워크플로를 **지금 도는 커밋**을 `tag`에 넣어 실행한다. **backup이 없어졌으면 deploy 워크플로로는 안 된다.** 배포 직전 백업이 backup 컨테이너 안에서 돌아서(`ops/deploy.sh`) 종료 코드 10으로 멈춘다. 아래 "백업이 12시간 넘게 성공하지 않음"의 명령으로 다시 만든다.

### MySQL 멈춤 (`mysql-down`, 2분 지속)
- **의미**: blackbox가 `mysql:3306`에 2분 넘게 연결하지 못했다. 앱이 DB를 쓸 수 없다. 메시지는 멈춘 뒤 3~4분에 온다(수집 15초, 평가 1분, 메시지 묶음 대기 30초가 더해진다. 로컬 측정 약 3분 30초). **연결은 받지만 쿼리에 답하지 못하는 상태는 이 알림이 못 잡는다**(멈춰 세운 MySQL에도 포트 연결은 성공하는 것을 로컬에서 확인했다). 그때는 커넥션 풀 알림과 worker 로그로 본다.
- **먼저 볼 것**: `docker compose -p gyeongjung ps -a mysql`(멈췄는지, 재시작을 반복하는지), `docker compose -p gyeongjung logs --tail 100 mysql`(종료 이유), 디스크 여유(`df -h /`)
- **조치**: 멈춰 있으면 `docker compose -p gyeongjung start mysql`. 만들어진 컨테이너를 그대로 켜므로 설정이 바뀌지 않는다. 시작하지 못하면 로그의 오류(디스크 부족, 데이터 파일 손상 등)를 먼저 고친다. **`mysql-data` 볼륨은 지우지 않는다.** 데이터를 되살려야 하면 아래 "복구 절차"를 따른다.

### nginx 멈춤 (`nginx-down`, 2분 지속)
- **의미**: blackbox가 `http://nginx:80/healthz`에서 2분 넘게 정상 응답을 받지 못했다. 외부에서 서비스에 접속할 수 없다. 메시지가 오는 시간은 위 MySQL과 같다. 이 경로는 api와 상관없이 nginx가 직접 답하므로 api 장애로는 울리지 않는다(그때는 아래 "api 부족"). 10분이 넘으면 인증서 지표도 사라져서 `tls-cert-expiry`가 "인증서 지표가 없습니다"로 함께 울린다(원인이 같으니 nginx만 살리면 된다).
- **먼저 볼 것**: `docker compose -p gyeongjung ps -a nginx`, `docker compose -p gyeongjung logs --tail 100 nginx`(설정이나 인증서 오류)
- **조치**: 멈춰 있으면 `docker compose -p gyeongjung start nginx`. 인증서나 설정 오류로 시작하지 못하면 그 오류를 먼저 고친다(아래 "서버 인증서 만료가 14일 이내"와 "설정 변경이 장애를 냈을 때"). 요청을 바로 받는지는 `docker compose -p gyeongjung exec nginx wget -q -O - http://127.0.0.1/healthz`로 본다.

### api 부족 (`api-replicas-low`, 2분 지속)
- **의미**: Prometheus가 지표를 받는 api가 2개보다 적다. 1개면 서비스는 되지만 여유가 없고, 0개면 외부 요청이 모두 502나 504로 실패한다(nginx 로그에 `api could not be resolved`가 되풀이된다). 배포 중에 잠깐 줄어드는 것(로컬 측정 15초)으로는 울리지 않는다.
- **먼저 볼 것**: `docker compose ps -a api`(멈췄는지, 재시작을 반복하는지), `docker compose logs --tail 200 api`(종료 이유), "앱 프로세스 재시작"의 `docker inspect` 명령(`OOMKilled`). `mysql-down`이 함께 왔으면 MySQL부터 본다.
- **조치**: 멈춰 있으면 `docker compose start api`. 멈춘 것만 같은 이미지로 다시 켠다(로컬에서 확인). 컨테이너가 없어졌으면 손으로 `up -d` 하지 않고(이유는 "타깃 다운"과 같다) deploy 워크플로를 **지금 도는 커밋**을 `tag`에 넣어 실행한다. 컨테이너는 2개 다 healthy인데 알림이 이어지면 Prometheus가 api를 못 찾는 것이니 `docker compose logs --tail 100 prometheus`를 본다.

### DB 커넥션 풀 90% 초과 (`hikari-pool-high`, 2분 지속)
- **의미**: 요약에 적힌 worker나 api 하나가 DB 연결 대부분을 쓰고 있다. 느린 쿼리나 연결 누수, 요청 폭주일 수 있다.
- **먼저 볼 것**: 대시보드의 "프로세스"에서 그 주소를 고르고 "DB 커넥션 풀", "DB 연결 (사용 중)". 실행 중인 쿼리는
  `docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" -e "SHOW FULL PROCESSLIST"'`
- **조치**: 오래 걸리는 쿼리를 찾아 원인을 고친다. 급하면 다시 시작해 연결을 새로 맺는다(방법은 "JVM 힙 사용률 85% 초과"와 같다).

### 디스크 여유 15% 미만 (`disk-low`, 5분 지속)
- **의미**: 서버 디스크가 거의 찼다. 가득 차면 DB와 백업이 모두 멈춘다.
- **먼저 볼 것**: `df -h /`, `docker system df`, 대시보드의 "호스트 디스크 여유 (%)"
- **조치**: 우리 이미지의 오래된 태그를 지운다(`./ops/prune-images.sh --dry-run`으로 목록을 먼저 보고 `./ops/prune-images.sh`로 지운다. 최신 2개와 실행 중인 이미지는 남는다). 서버 전체를 정리하는 prune 명령은 같은 서버의 다른 서비스 이미지와 볼륨까지 지울 수 있어서 쓰지 않는다. 로그와 백업은 이미 한도가 있다(Docker 로그 10MB×3, MySQL 슬로우 로그 20MB×3과 14일, 앱 로그 1GB, 백업 14일과 합계 2GB, Prometheus 15일과 1GB). 그래도 부족하면 디스크를 늘린다.

### 호스트 가용 메모리 10% 미만 (`host-memory-low`, 5분 지속)
- **의미**: 서버 전체의 가용 메모리가 10% 아래다. 가득 차면 리눅스가 프로세스를 강제로 죽인다(OOM). 컨테이너마다 거는 `mem_limit`과 달리 서버 전체를 본다.
- **먼저 볼 것**: `docker stats --no-stream`으로 어느 컨테이너가 많이 쓰는지, 대시보드의 "호스트 메모리". 서버(리눅스)에서는 `free -h`, `dmesg | grep -i "out of memory"`로 이미 죽은 프로세스가 있는지 본다 (이 두 명령은 리눅스 전용이라 첫 배포(#14)에서 확인한다).
- **조치**: 가장 많이 쓰는 서비스를 찾아 원인을 본다(보통 JVM 힙이 늘었거나 MySQL). 급하면 그 서비스를 `docker compose restart <서비스>`로 푼다. 반복되면 컨테이너 한도의 합이 서버 메모리를 넘는지 본다. 서버 메모리를 늘리는 것이 마지막 수단이다.
- **알림 제목이 `DatasourceNoData`이고 요약이 "측정할 수 없습니다"면** 메모리가 부족한 것이 아니라 측정이 안 되는 것이다. `docker compose ps node-exporter`와 `docker compose logs --tail 100 node-exporter`를 보고, 죽었으면 `docker compose up -d node-exporter`.

### 사용자 제보: 429나 503 응답
알림은 없고 사용자나 로그에서 알게 되는 경우다. nginx가 과부하 방어로 요청을 거절한 것이다.
- **의미**: `429`는 한 IP가 요청을 너무 빨리 보냈을 때다. 쓰기(POST, PUT, PATCH, DELETE)와 읽기(나머지)를 따로 세므로, 로그의 메서드로 어느 한도인지 가른다. `503`은 동시에 처리 중인 요청이 IP당 또는 서버 전체 한도를 넘었을 때이고 읽기 요청도 센다. `/healthz`는 둘 다 받지 않는다. 다만 `503`은 api가 직접 줄 수도 있어서 상태만으로는 한도 때문인지 알 수 없다.
- **먼저 볼 것**: `docker compose logs --tail 500 nginx | grep -E '" (429|503) '`. 로그의 `ip=`로 어느 IP가 거절됐는지 본다. **503은 같은 줄의 `upstream=`으로 출처를 가른다.** `upstream=-`이면 nginx가 api를 부르지 않고 거절한 것(한도)이고, `upstream=`에 주소가 있으면 api가 503을 준 것이다. 한도 거절이 한 IP에 몰리면 남용이나 오작동 클라이언트이고, 여러 IP에 퍼져 있으면 실제 사용 증가나 서버 지연이다. 한도 거절 503이 많으면 api가 느려져 요청이 쌓인 것은 아닌지 `docker stats --no-stream`과 api 로그를 본다.
- **조치**: `upstream=-`로 한도 거절이 확인되고 정상 사용자가 막히는 것이면 서버 `.env`의 한도(`LIMIT_WRITE_RATE`, `LIMIT_WRITE_BURST`, `LIMIT_READ_RATE`, `LIMIT_READ_BURST`, `LIMIT_CONN_PER_IP`, `LIMIT_CONN_TOTAL`)를 올리고 `docker compose up -d nginx`로 컨테이너를 다시 만든다(`nginx -s reload`로는 반영되지 않는다). 남용이면 Cloudflare에서 그 IP를 막는다. `upstream=`에 주소가 있는 503은 한도를 올려도 풀리지 않으니 api 로그에서 원인을 찾는다. 수치의 근거와 기본값은 `docs/overload-protection.md`.

### 백업이 12시간 넘게 성공하지 않음 (`backup-stale`, 5분 지속)
- **의미**: 마지막 성공한 백업이 12시간을 넘었거나(정기 백업이 두 번 연속 실패), 지표가 아예 없다(backup 컨테이너가 죽었거나 한 번도 안 돌았다). 요약 문구가 둘을 구분한다. 새 환경(지표 볼륨이 비어 있음)에서 첫 백업이 스키마가 생기기 전에 건너뛰어지면 5분 뒤 "지표 없음"으로 울리는 것이 정상이고, worker가 건강해진 뒤 수동 백업으로 해소한다.
- **먼저 볼 것**: `docker compose ps backup`, `docker compose logs --tail 100 backup`, `docker compose exec backup ls -lt /backups`
- **조치**: 컨테이너가 죽었으면 `docker compose start backup`. 없어졌으면 deploy 워크플로로는 안 된다(배포 직전 백업이 backup 컨테이너 안에서 돌아 종료 코드 10으로 멈춘다). worker 이미지와 같은 커밋의 backup 이미지로 다시 만든다(배포가 둘을 같은 태그로 올린다, `ops/deploy.sh`):
  ```
  APP=$(sudo -H -u gyeongjung-deploy docker inspect -f '{{.Config.Image}}' $(sudo -H -u gyeongjung-deploy docker compose -p gyeongjung ps -a -q worker))
  BAK=${APP/gyeongjung-server:/gyeongjung-backup:}
  echo "$APP $BAK"
  sudo -H -u gyeongjung-deploy env BACKUP_IMAGE="$BAK" docker compose -p gyeongjung up -d --no-build backup
  ```
  `echo`가 `ghcr.io/…/gyeongjung-backup:<커밋>` 꼴이 아니면 진행하지 않는다. 이미지가 서버에 없으면 compose가 받아 온다(빌드는 하지 않는다, 로컬에서 확인). 서버에서는 실행해 본 적 없다. 로그의 원인(DB 비밀번호, 디스크 가득, mysql 다운)을 고친 뒤 `docker compose exec backup /ops/backup/backup.sh`로 수동 백업한다. 성공하면 알림이 몇 분 안에 해소된다.
- backup 로그에 `시간 상한`이 있으면 백업이 정한 시간(`BACKUP_TIMEOUT_SECONDS`, 기본 1800초) 안에 끝나지 않아 중단된 것이다. `mysqldump`가 멈췄는지(DB 상태)를 본다. 서버 밖 복사는 5분 상한이 따로 있어서, 멈추면 `서버 밖 복사 실패` 알림이 온다. 중단돼도 다음 일정에 다시 시도하므로 이 알림은 그것도 계속 실패할 때 울린다.

### 디스코드 메시지 `[환경] WARN 수집 끊김` (#10)
- **의미**: 운행 시간(05:00~01:00)에 5분 넘게 위치를 받지 못했다. 본문은 `HH:mm:ss부터 N분째 (원인 X)`이다. 원인: `TRANSPORT`(연결 실패, 시간 초과), `API_ERROR`(서울의 오류 응답), `MALFORMED`(응답 형식이 다름), `BUDGET`(하루 호출 한도 소진), `ERROR`(그 밖의 예외), `RESTART`(worker가 꺼져 있던 동안), `STALL`(실패 없이 차례가 늦어짐). 기록이 DB 오류로 실패하면 다음 차례에 다시 쓰고 알림은 다시 보내지 않는다.
- **먼저 볼 것**: 대시보드 `수집기`의 "결과별 분당 호출". `failure`가 오르면 부르고 있지만 실패하는 것이고, 세 선이 모두 0이면 부르지 않는 것이다(예산 소진이면 "오늘 호출 수"가 950). 원인은 로그로 본다: `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung logs --since 15m worker | grep -E '서울 위치를 받지 못했다|수집 차례가 예상하지 못한|끊김을'`
- **조치**: 서울 쪽 문제(`TRANSPORT`, `API_ERROR`)는 회복을 기다린다. `ERROR`는 로그의 예외로 앱 버그를 찾는다. `BUDGET`은 장부(`api_call_ledger`)와 폴링 주기를 본다. 회복되면 `INFO 수집 복구`가 오고, 끊긴 구간은 `collection_gap`에 남는다.

### 디스코드 메시지 `[환경] WARN 폴링 멈춤` (#10)
- **의미**: 운행 시간에 5분 넘게 폴링 차례가 끝나지 않았다(걸렸거나 루프가 죽음). 결과를 받아야 움직이는 "수집 끊김"으로는 잡히지 않는 경우다.
- **먼저 볼 것**: worker 로그의 마지막 줄과 그 시각. 10분이 되면 worker가 스스로 종료하고 Docker가 다시 띄운다.
- **조치**: 그 전에 풀리면 `INFO 폴링 재개`가 온다. 풀리지 않으면 아래 "폴링 멈춤, 재시작"으로 이어진다.

### 디스코드 메시지 `[환경] CRITICAL 폴링 멈춤, 재시작` (#10)
- **의미**: 폴링이 10분 넘게 멈춰 worker가 스스로 종료했다. `process-restarted` 알림이 같이 온다.
- **조치**: 다시 뜬 뒤 `수집: 받음` 로그가 나오는지 본다. 반복되면 종료 직전 로그로 원인을 조사한다.

### 디스코드 메시지 `[환경] INFO 수집 복구`, `INFO 폴링 재개` (#10)
조치는 필요 없다. 수집 복구는 끊긴 구간(`HH:mm:ss ~ HH:mm:ss (N분)`)을 알려 준다.

### 디스코드 메시지 `[환경] INFO 지난 수집 끊김`, `INFO 운행 종료로 끊김 마감` (#10)
- **지난 수집 끊김**: 끊김이 지나간 뒤에야 5분을 넘은 걸 알았다. 실패가 5분을 넘기 전에 회복했는데 성공 사이는 5분을 넘었거나, worker가 밤을 넘겨 꺼져 있다 다시 떴을 때 밤 앞 구간이다. 본문은 `HH:mm:ss ~ HH:mm:ss (N분, 원인 X)`이고 `collection_gap`에 닫힌 행으로 남는다. 이미 끝났으니 반복되는지만 본다.
- **운행 종료로 끊김 마감**: 끊긴 채 01:00이 지나 그날 구간을 01:00에 닫았다. 05:00 뒤에도 실패하면 그날 구간으로 `WARN 수집 끊김`이 새로 온다.

### 디스코드 메시지 `[환경] WARN 공휴일 갱신 실패` (#129)
- **의미**: 특일 API에서 앞으로 12개월의 공휴일을 받지 못했다. 저장된 공휴일을 그대로 쓰므로 바로 문제가 되지는 않는다. 하루 뒤 다시 시도하고, 그때도 실패하면 다시 알린다.
- **먼저 볼 것**: 본문 끝의 원인. `403`이면 키가 틀렸거나 만료됐고, `timed out`이면 API가 느린 것이고, `결과 코드 N`이면 API가 오류를 준 것이다.
- **조치**: 키 문제면 `docs/deploy.md`의 "특일 API 키". 그 밖에는 다음 날을 기다린다. 며칠 이어지면 가까운 공휴일이 들어 있는지 보고, 없으면 아래처럼 손으로 넣는다.

### 디스코드 메시지 `[환경] WARN 시간표 N건 중 M건 갱신 실패` (#130)
- **의미**: 한 달에 한 번 받는 열차 시간표 중 M건(역 하나의 평일표나 휴일표가 1건)을 KRIC에서 받지 못했다. 나머지는 저장했고, 실패한 역은 이전 시간표를 그대로 쓴다. 하루 뒤 실패한 것만 다시 받고, 그때도 실패하면 다시 알린다.
- **먼저 볼 것**: 본문 끝의 첫 실패. `timetable:WEEKDAY:K123`은 구리역(K123)의 평일표, `HOLIDAY`는 휴일표다. 나머지는 worker 로그의 `시간표 갱신 실패`에서 본다.
  - 거의 다 실패했으면 키나 KRIC 전체의 문제다. `결과 코드 N`이면 KRIC이 오류를 준 것이고, `timed out`이면 느린 것이다.
  - 몇 건만 `결과 코드 03`이면 KRIC에 그 역의 표가 없는 것이다.
  - 예외에 `SQL`이나 `JDBC`가 있으면 KRIC에서는 받았는데 DB에 저장하지 못한 것이다.
- **제목이 `시간표 기한 확인 실패`이면**: 마지막 성공 시각을 DB에서 읽지 못해 아무것도 받지 않은 것이다. MySQL이 정상인지 본다.
- **조치**: 키 문제면 `docs/deploy.md`의 "KRIC API 키". 저장 실패면 다시 받아도 같은 오류가 날 수 있으니 worker 로그의 예외를 보고 원인을 고친다. 그 밖에는 다음 날을 기다린다. 같은 역의 `03`이 며칠 이어지면 배치에서 그 표를 빼는 이슈를 만든다.
- **한 번도 받지 못한 역**: 이전 시간표가 없어 그 역의 지연을 판단할 수 없다. 아래로 저장된 표의 수를 본다. 모두 받았으면 `WEEKDAY`와 `HOLIDAY`가 57씩이다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "select kind, count(distinct station_code) stations, count(*) stops from timetable group by kind;"
  ```

### 디스코드 메시지 `[환경] WARN 통과 기록 실패` (#132)
- **의미**: 저장한 위치를 역 통과 기록(`passage`)으로 바꾸지 못했다. 위치 수집은 계속되므로 데이터를 잃지 않는다. 새 위치가 저장될 때마다 밀린 것까지 다시 하고, 이어서 실패하는 동안 더 알리지 않는다. 다시 되면 `INFO 통과 기록 복구`가 온다. 실패한 채로 worker가 다시 켜지면 복구 알림은 오지 않는다.
- **먼저 볼 것**: 복구 알림이 왔는지. 몇 분이 지나도 안 왔으면 본문 끝의 원인과 worker 로그의 `통과 기록 실패`, 그리고 아래로 얼마나 밀렸는지 본다. `behind`가 0에 가까우면 따라잡은 것이다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "select (select max(id) from raw_position_event) - last_event_id as behind, updated_at from passage_progress;"
  ```
- **조치**: DB 연결 문제면 위 "MySQL 멈춤"을 따른다. 같은 SQL 오류가 이어지면 다시 해도 실패하므로 원인을 고쳐 배포한다. 밀린 것은 고친 뒤 저절로 채워진다.
- **로그에 `역 표에 없는 역이라 통과로 기록하지 않았다`가 있으면**: `station` 표에 그 역을 넣어 배포한 뒤, worker를 멈추고 진행 번호를 지우고 다시 켠다. 켜지면서 처음부터 다시 기록한다. 이미 있는 시각은 바뀌지 않고, 비어 있던 예정 시각만 지금 시간표로 채워진다. 켠 채로 지우면 기록 중이던 것이 번호를 되살릴 수 있다. 멈춘 동안은 수집도 멈추므로 이어서 실행한다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung stop worker
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "delete from passage_progress;"
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung start worker
  ```

### 임시공휴일을 손으로 넣는다 (#129)
특일 API에 늦게 올라온 임시공휴일은 빠질 수 있고, 그러면 그날 열차를 평일 시간표와 비교한다. 날짜와 이름을 바꿔 서버에서 실행한다. 재시작 없이 반영된다. 그날 이미 지나간 열차는 평일 시간표로 기록돼 있으므로, 넣은 뒤에 아래 "지난 날의 예정 시각을 다시 채운다"도 한다.
```
DAY=2027-05-06; NAME=임시공휴일
sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql --default-character-set=utf8mb4 -u"$MYSQL_USER" gyeongjung' <<SQL
insert into holiday (holiday_date, name, manual, created_at, updated_at)
values ('$DAY', '$NAME', true, utc_timestamp(3), utc_timestamp(3)) as entered
on duplicate key update name = entered.name, manual = true, updated_at = entered.updated_at;
select holiday_date, name, manual from holiday where holiday_date = '$DAY';
SQL
```
- `manual`이 `1`인 줄이 나오면 들어간 것이다. 배치는 이 행을 고치거나 지우지 않는다.
- 취소된 공휴일은 배치가 지우지 않는다. `delete from holiday where holiday_date = '날짜'`로 지운다. 특일 API가 그 날짜를 계속 주면 다음 갱신(최대 7일 뒤)에 다시 들어오므로, 그 뒤에 한 번 더 확인한다.

### 지난 날의 예정 시각을 다시 채운다 (#133)
통과 기록의 예정 시각(`passage.scheduled_at`)은 처음 기록한 값을 지킨다. 그래서 시간표를 잘못 고른 날은 공휴일이나 시간표를 고쳐도 지연이 틀린 채로 남는다. 공휴일을 늦게 넣었거나 그날 쓸 시간표를 받지 못했을 때, 먼저 그것을 고친 뒤 날짜를 바꿔 서버에서 실행한다.
```
DAY=2027-05-06
sudo -H -u gyeongjung-deploy docker compose -p gyeongjung stop worker
sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<SQL
start transaction;
update passage set scheduled_at = null where service_date = '$DAY';
update passage_progress
set last_event_id = least(last_event_id, (
    select min(id) - 1 from raw_position_event where received_at >= '$DAY' - interval 5 hour));
commit;
SQL
sudo -H -u gyeongjung-deploy docker compose -p gyeongjung start worker
```
- 운행일은 KST 04:00에 시작한다. DB는 UTC라서 전날 19:00, 곧 그날 0시에서 5시간을 뺀 때부터 다시 기록한다.
- 그날과 그 뒤를 다시 기록한다. 그 뒤 날짜는 비어 있던 예정 시각만 지금 시간표로 채워지고, 진입과 도착 시각은 어느 날도 바뀌지 않는다.
- 번호를 앞으로 옮기지 않는다(`least`). 아직 밀려 있을 때 앞으로 옮기면 그 사이의 통과가 빠진다.
- #133보다 옛 버전으로 되돌린 적이 있으면 그동안의 통과는 예정 시각이 비어 있다. 다시 배포한 뒤, 되돌린 기간의 첫 운행일(04:00 전에 되돌렸으면 전날)을 `DAY`로 실행한다. #133의 첫 배포가 되돌아갔으면 수집을 시작한 `2026-12-18`로 한다.
- #142를 처음 배포한 뒤에는 아래 결과가 `14`가 되면 `DAY=2026-12-18`로 한 번 실행한다. 그 전에 지나간 일산행(71xx)과 임진강 셔틀(26xx)의 예정 시각이 채워진다. 받지 못한 표가 있으면 다음 날 다시 받으므로 그때까지 기다린다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "select count(*) from schedule_batch where name like 'timetable:%' and right(name, 4) in ('K323', 'K324', 'K325', 'K326', 'K335', 'K336', 'K337');"
  ```
- #142의 첫 배포가 되돌아갔으면 다시 배포한 뒤 아래를 먼저 실행하고, 위의 `14`부터 이어서 한다. 옛 버전이 셔틀 시간표를 홀짝이 반대인 채로 받아 뒀을 수 있고, 그대로 두면 셔틀의 지연이 틀린 값으로 남는다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung stop worker
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "start transaction; delete from timetable where train_no like '26%'; delete from schedule_batch where name like 'timetable:%' and right(name, 4) in ('K323', 'K324', 'K325', 'K326', 'K335', 'K336', 'K337'); update passage set scheduled_at = null where train_no like '26%'; commit;"
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung start worker
  ```
- worker를 멈춘 동안은 수집도 멈추므로 이어서 실행한다. 켠 채로 하면 기록 중이던 것이 번호를 되살릴 수 있다.
- **확인**: 위 "통과 기록 실패"의 `behind`가 0에 가까워진 뒤 아래를 본다. 보통 3% 안팎이 비어 있다. 시발역은 도착 예정 시각이 없어 판정하지 않아서다. 훨씬 많으면 그날 쓸 시간표가 없는 것이다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "select service_date, count(*) as passages, round(100 * avg(scheduled_at is null), 1) as empty_percent from passage group by service_date order by service_date desc limit 14;"
  ```

### UptimeRobot 메일 `경중 수집 지연` Down (#69)
- **의미**: 서버 밖에서 5분마다 공개 주소의 열차 조회를 불러 본 결과, 응답에 `"status":"DELAYED"`가 있다(운행 시간에 마지막 수집 후 5분 넘게 지남). 디스코드와 상관없이 메일로 온다.
- **먼저 볼 것**: 메일의 사유. `Keyword has been found`이면 수집이 멈춘 것이다. 사유가 다르면 api나 nginx, Cloudflare 문제일 수 있다.
- **조치**: 디스코드 알림이 왔는지와 상관없이 `docker compose -p gyeongjung ps -a worker`부터 본다. 멈춰 있으면 위 "타깃 다운"의 조치를 따른다. 떠 있으면 위 `수집 끊김`의 로그 명령으로 원인을 찾고, 실패 로그가 없으면 `폴링 멈춤`을 본다. 디스코드 알림이 오지 않았으면 수집을 살린 뒤 아래 "운영 알림이 오지 않을 때"도 본다.
- **주의**: 01:00에 온 Up 메일은 복구가 아닐 수 있다. 수집을 쉬는 01:00~05:00에는 상태가 `CLOSED`라 Up이 된다. 계속 고장이면 05:05 이후에 다시 Down이 온다.

### 운영 알림이 오지 않을 때 (#10)
worker의 디스코드 전송은 재시도하지 않고, 실패하면 worker 로그에 WARN만 남긴다(HTTP 상태나 예외 종류와 알림 제목만, 주소는 남기지 않는다). `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung logs --since 1h worker | grep '디스코드 알림 실패'`로 본다. 웹훅이 비어 있으면 알림이 로그로만 간다(`docs/deploy.md`의 "Discord 웹훅" 4번으로 확인).

### 디스코드 메시지 `[환경] 백업 실패: …`
`backup.sh`가 실패했다. 위 "백업이 12시간 넘게 성공하지 않음"과 같은 순서로 로그에서 원인을 찾는다. 실패한 시도는 파일도 지표도 남기지 않는다.

### 디스코드 메시지 `[환경] 용량 정리 실패…`
새 백업은 저장됐고, 합계 2GB를 넘은 오래된 백업을 지우는 일만 실패했다. 서버 밖 복사는 그대로 진행된다. backup 로그에서 `용량 정리 실패 (상한 …)` 앞의 `stat`이나 `rm` 오류를 보고 `/backups`의 권한과 디스크를 확인한다. 상한은 `backup.sh`의 기본값(2147483648)이고 compose가 넘기지 않아 `.env`로는 바뀌지 않는다. 배포는 멈추지 않는다(`backup.sh`가 3으로 끝나고 배포는 경고만 남긴다). 방치하면 백업이 디스크를 계속 채운다.

### 디스코드 메시지 `[환경] 서버 밖 복사 실패: …`
서버 안 백업은 저장됐고 서버 밖으로 복사만 실패했다(종료 코드 124면 5분 안에 끝나지 않은 것). 배포는 멈추지 않는다. `OFFSITE_URL`과 저장소 키, 네트워크를 확인한다. 고친 뒤 `docker compose exec backup /ops/backup/backup.sh`로 새 백업을 만들면 함께 복사된다. 서버가 사라질 때를 대비한 사본이므로 오래 방치하지 않는다.

### 서버 인증서 만료가 14일 이내 (`tls-cert-expiry`, 10분 지속)
- **의미**: nginx가 지금 내주는 인증서가 14일 안에 만료된다. Let's Encrypt 인증서는 만료 약 30일 전부터 갱신되므로 갱신이 2주 넘게 실패했다는 뜻이다. 요약이 "지표가 없습니다"이면 nginx나 blackbox가 안 도는 것이다. 이 규칙은 갱신 컨테이너가 죽어서 "갱신 실패" 메시지도 못 보내는 경우의 안전망이다. **만료되면 Cloudflare Full (strict)가 연결을 거절한다(526).**
- **먼저 볼 것**:
  ```
  docker compose -p gyeongjung ps certbot-renew nginx blackbox
  docker compose -p gyeongjung logs --tail 100 certbot-renew
  docker compose -p gyeongjung exec certbot-renew certbot certificates
  docker compose -p gyeongjung exec nginx wget -q -O - 'http://blackbox:9115/probe?module=tls_expiry&target=https://nginx:443/healthz' | grep -E 'probe_success|probe_ssl_earliest_cert_expiry'
  ```
  마지막 줄의 만료일은 epoch 초이고, `probe_success`가 1이면 nginx의 HTTPS가 응답한다는 뜻이다. **클라이언트 인증서 확인(`AOP_VERIFY`, 아래 "클라이언트 인증서(Authenticated Origin Pulls)")이 `on`이면 이 probe는 클라이언트 인증서를 내밀 수 없어 nginx가 400으로 거절하므로 `probe_success`가 0이다.** 그래도 만료일은 그대로 나오고(2026-12-07 `verify.sh`에서 실제 blackbox로 확인) 이 알림 규칙은 만료일만 쓰므로 `on`에서는 만료일만 본다.
- **조치**: 위 `ps`에서 멈춘 서비스를 먼저 살린다. `certbot-renew`가 멈췄으면 `docker compose -p gyeongjung up -d certbot-renew`, `blackbox`가 멈췄으면(요약이 "지표가 없습니다"일 때) `docker compose -p gyeongjung up -d blackbox`, `nginx`가 멈췄으면 `docker compose -p gyeongjung up -d nginx`. nginx가 인증서 오류로 시작하지 못하면(`docker compose -p gyeongjung logs --tail 100 nginx`) 그 오류를 먼저 고친다. 볼륨의 인증서는 `docker compose -p gyeongjung --profile tls run --rm -e TLS_DOMAIN=api.<도메인> --entrypoint sh certbot /hooks/check-cert.sh`로 점검하고, 파일이 없거나 짝이 맞지 않으면 `docs/deploy.md` 7절대로 다시 발급한다. 그다음 로그에서 갱신이 실패하는 원인(아래 "인증서 갱신에 실패했다")을 고친 뒤 `docker compose -p gyeongjung exec certbot-renew certbot renew`로 직접 갱신한다. 갱신 시기가 아니면(만료까지 30일 넘게 남음) 아무 일도 하지 않는다. 갱신되면 nginx가 10분 안에 스스로 재로드하고, 급하면 `docker compose -p gyeongjung exec nginx nginx -s reload`. 갱신된 뒤 알림이 몇 분 안에 해소되는지 본다.

### 방문자용(Cloudflare) 인증서 만료가 10일 이내 (`edge-tls-cert-expiry`, 10분 지속)
- **의미**: 방문자가 받는 인증서(Cloudflare Universal SSL)가 10일 안에 만료된다. Cloudflare는 만료 약 30일 전부터 갱신을 시도하므로 3주 가까이 갱신이 안 된 것이다. 서버 인증서와 달리 이 갱신은 우리가 하지 않는다. 요약이 "지표가 없습니다"이면 blackbox가 안 돌거나 이 서버에서 공개 주소(`https://api.<도메인>`)로 접속하지 못하는 것이다(서버의 DNS나 인터넷 연결, Cloudflare 장애). 만료되면 방문자의 브라우저가 인증서 오류를 보여 준다. 서버 쪽 서비스와 서버 인증서는 영향이 없다.
- **먼저 볼 것**:
  ```
  docker compose -p gyeongjung ps blackbox
  docker compose -p gyeongjung exec nginx wget -q -O - 'http://blackbox:9115/probe?module=tls_expiry&target=https://api.<도메인>/healthz' | grep -E 'probe_success|probe_ssl_earliest_cert_expiry'
  ```
  `probe_success`가 1이고 만료일(epoch 초)이 나오면 서버에서 공개 주소가 읽히는 것이다. 서버 밖에서는 `openssl s_client -connect api.<도메인>:443 -servername api.<도메인> </dev/null 2>/dev/null | openssl x509 -noout -enddate`로 방문자가 받는 인증서의 만료일을 본다.
- **조치**: 요약이 "지표가 없습니다"이면 `blackbox`를 살리고(`docker compose -p gyeongjung up -d blackbox`) 위 조회로 서버에서 공개 주소가 읽히는지(`probe_success`가 1인지) 본다. 만료일이 실제로 가까우면 Cloudflare 대시보드의 SSL/TLS > 에지 인증서에서 범용 인증서의 상태와 만료일을 확인한다(평소에는 "활성"과 만료일이 보인다). 상태가 이상하면 Cloudflare 문서나 지원에 문의한다. 갱신이 막히는 흔한 원인(DNS 레코드를 프록시 끔으로 바꿈, CAA 레코드 제한 등)이 있다고 알려져 있지만 이 서비스에서 확인한 절차는 아니다.

### 디스코드 메시지 `[환경] 인증서 갱신에 실패했다(certbot 종료 코드 N)`
- **의미**: 갱신 컨테이너가 `certbot renew`에서 실패했다. 실패가 이어지면 12시간마다 같은 메시지가 온다. 만료까지는 아직 여유가 있을 수 있으니(갱신은 만료 30일 전부터 시도한다) 알림 직후에 바로 서비스가 멈추지는 않는다.
- **먼저 볼 것**: `docker compose -p gyeongjung logs --tail 200 certbot-renew`
- **가능한 원인**(일반적으로 알려진 것이고 이 서버에서 겪은 것은 아직 없다): Cloudflare 토큰이 만료되거나 폐기되거나 권한이 바뀜(서버 `.env`의 `CLOUDFLARE_CREDENTIALS_FILE` 경로, 파일 내용과 권한 600 확인), Let's Encrypt 한도(같은 이름은 7일에 5번), DNS 전파 지연, 네트워크.
- **조치**: 원인을 고친 뒤 `docker compose -p gyeongjung exec certbot-renew certbot renew`로 다시 시도한다. 갱신 전체 과정을 인증서를 바꾸지 않고 시험하려면 `... certbot renew --dry-run`(스테이징 서버를 쓰고 배포 훅은 돌리지 않는다). 토큰 파일을 새 파일로 바꿔 끼웠다면 컨테이너가 옛 파일을 계속 볼 수 있으니 `docker compose -p gyeongjung up -d --force-recreate certbot-renew`로 다시 만든다.

### 디스코드 메시지 `[환경] 새 인증서는 받았지만 볼륨에 넣지 못했다(…)`
- **의미**: certbot은 새 인증서를 받아 두었는데 nginx가 읽는 볼륨(`tls-certs`)에 복사하지 못했다. nginx는 옛 인증서를 계속 쓰므로 만료가 다가오면 "서버 인증서 만료가 14일 이내" 알림으로 이어진다. 갱신 컨테이너가 12시간마다 다시 넣으려고 시도하고 실패하면 같은 메시지를 다시 보낸다.
- **먼저 볼 것**: `docker compose -p gyeongjung logs --tail 200 certbot-renew`(복사 훅의 오류 메시지), `df -h`(디스크 가득), 볼륨 권한
- **조치**: 원인(디스크 공간 등)을 고친 뒤 `docker compose -p gyeongjung restart certbot-renew`를 하면 시작하자마자 한 번 확인해서 다시 넣는다. 넣어지면 nginx가 10분 안에 스스로 재로드하고, 급하면 `docker compose -p gyeongjung exec nginx nginx -s reload`.

## 시크릿이 유출됐거나 의심될 때
채팅, 로그, 화면에 시크릿(비밀번호, 웹훅 주소, API 토큰, 개인 키)이 보였다면 유출로 본다.
1. 무엇이 노출됐는지 이름으로 정한다(`docs/deploy.md`의 "시크릿 교체"의 절 이름).
2. 위험이 큰 것부터 본다: Cloudflare API 토큰(DNS를 바꿀 수 있다), 개인 키, 웹훅, 나머지 순서다.
3. 유출이 확실하면 **그 시크릿을 먼저 무효화**하고(Cloudflare 토큰 삭제, Discord 웹훅 삭제 등) 그다음 `docs/deploy.md`의 "시크릿 교체" 순서로 새것을 연결하고 확인한다.
4. 노출된 곳(채팅 기록, 로그, 문서)에 값이 남아 있으면 지우고, 무엇이 왜 노출됐는지 사건으로 기록한다.

## 배포 실패 대응
배포는 GitHub의 deploy 워크플로로 하고(`docs/deploy.md`, main에 머지하면 자동), 결과는 디스코드 배포 알림과 종료 코드로 알 수 있다. 서버에서 볼 기록은 배포 사용자의 `~/.gyeongjung/deploy.log`(호출마다 줄 단위)와 `docker compose -p gyeongjung logs --tail 200 <서비스>`다.

| 종료 코드 | 의미 | 서버 상태 | 조치 |
|---|---|---|---|
| 4 | 자동 배포인데 배포할 변경이 없음(문서와 시험만 바뀜, 이미 배포된 버전) | 서버 파일만 최신, 컨테이너는 그대로 | 할 일 없음. 알림도 오지 않는다 |
| 13 | 배포는 성공했지만 배포 뒤 점검이 실패하거나 이웃 컨테이너가 배포 전과 다름 | 새 버전 | 두 가지를 따로 본다. ① 로그에 "이웃 컨테이너가 배포 전과 다르다"가 있으면 **그 줄에 적힌 파일 이름**(`neighbors-<시각>.txt`)을 서버에서 `sudo -u gyeongjung-deploy cat ~gyeongjung-deploy/.gyeongjung/<파일 이름>`으로 본다. 가장 최근 파일은 다른 배포의 것일 수 있다. `<`가 배포 전, `>`가 배포 뒤 줄이고, 칸은 프로젝트, ID, 상태, 시작 시각, 재시작 횟수, 요청한 포트, 실제로 받은 포트다. 이웃 쪽 사람에게 그 시각에 자체 배포나 재시작이 있었는지 묻는다. "저장하지 못했다"가 나왔으면 파일이 없으니 `docker ps -a`로 이웃 컨테이너를 지금 본다. ② 이웃 변경과 상관없이 "배포 뒤 점검" 아래 FAIL 항목(이웃 서비스 상태, 메모리, 디스크)도 본다. 배포가 이웃을 망가뜨렸다면 이전 태그로 롤백한다 |
| 12 | 사전 점검이 막아서 배포를 시작하지 않음(자동 배포는 배포하기로 정한 뒤 서버에서 점검) | 바뀌지 않음 | 로그의 FAIL 항목(디스크, 포트, `.env`, 이웃 서비스 상태 등)을 고친다. 롤백처럼 급하면 `skip_preflight`를 켜서 다시 실행한다 |
| 10 | 배포 전 단계에서 멈춤(서버 파일 맞추기, 이미지 받기, 배포 직전 백업, compose 설정) | 바뀌지 않음 | 로그의 이유를 고치고 다시 실행한다. 백업 실패라면 `backup` 서비스와 디스크부터 본다. "서버에서 고친 파일이 있어서"면 아래 "자동 배포가 멈췄을 때" |
| 11 | 다른 배포가 진행 중 | 영향 없음 | 끝난 뒤에 다시 실행한다. 오래 걸리면 `deploy.log`와 `docker compose -p gyeongjung ps`로 멈춘 것은 아닌지 본다 |
| 20 | 새 버전이 확인을 통과하지 못해 **이전 버전으로 자동 롤백**됨 | 이전 버전. 이미지와 설정 파일(compose, `ops/`)을 함께 되돌림(#61). 로그에 "설정 파일을 되돌리지 못했다"가 있으면 설정은 새 버전 그대로이고 이미지만 되돌린 것 | 아래 "종료 코드 20의 원인 찾기"로 원인을 본다. 로그에 "이웃 컨테이너가 배포 전과 다르다"가 있으면 13의 ①처럼 그 줄에 적힌 차이 파일도 본다(롤백해도 이웃은 되돌아가지 않는다). DB 스키마가 비호환이면 아래 복구 절차를 따른다 |
| 30 | 롤백도 실패했거나 되돌릴 이전 버전이 없음(첫 배포 실패), 또는 서버 파일을 바꾸다 실패하고 되돌리지도 못함 | **그대로 둠**(조사용) | 로그에 "일부만 바뀌었을 수 있다"가 있으면 `sudo -H -u gyeongjung-deploy git status`로 바뀐 파일을 보고 원인(디스크 등)을 고친 뒤 `git reset --hard <로그의 원래 커밋>`으로 되돌린다. 그 밖에는 컨테이너를 지우지 말고 `docker compose -p gyeongjung ps`와 로그로 원인을 먼저 기록한다. 필요하면 아래 복구 절차를 따른다 |
| 126 | 서버가 명령을 거부함 | 영향 없음 | 배포 사용자의 `authorized_keys` 강제 명령 줄이 `docs/deploy.md`와 같은지 본다 |
| 255 | SSH 연결 실패(호스트 키 불일치 포함)이거나 배포 도중 연결이 끊김 | **확인 필요** | 연결이 끊겨도 서버의 배포는 끝까지 간다. 먼저 서버의 `deploy.log` 마지막 줄(`종료 ... 코드 N`)과 도는 worker의 이미지 태그로 결과를 본다. 끝난 기록이 없으면(서버 재부팅 등) deploy 워크플로를 **손으로** 다시 실행한다. 자동 배포는 태그만 보고 이미 배포된 것으로 여겨 확인 없이 끝난다. 그다음 호스트, 키, `DEPLOY_KNOWN_HOSTS`를 확인한다. 호스트 키가 바뀐 경고라면 서버가 다시 설치됐거나 중간에 누가 끼어든 것이므로 이유를 확인하기 전에는 값을 바꾸지 않는다 |

### 종료 코드 20의 원인 찾기
롤백이 실패한 새 컨테이너를 교체해서 `docker compose logs worker`에는 그 로그가 없다. 먼저 배포 워크플로 로그의 마지막 메시지로 어디서 실패했는지 가른다.
- **"worker가 unhealthy다" 또는 "worker가 시간 안에 healthy가 되지 않았다"**: 새 worker가 시작하지 못했거나 느리다. 앱 로그는 볼륨에 남는다. 서버의 저장소 폴더에서 다음을 실행한다(2026-12-09 서버에서 이 명령으로 원인을 찾았다).
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T worker sh -c 'grep -nE "APPLICATION FAILED|Exception|ERROR|Caused by|Started .*Application" /var/log/gyeongjung/gyeongjung.log | tail -40'
  ```
  실패한 시각의 `APPLICATION FAILED TO START`와 `Reason:`을 본다. 로그는 날짜나 50MB를 기준으로 `.gz`로 회전하므로 실패 시각의 로그가 현재 파일에 없으면 보관본에서 찾는다. 이 명령은 이미지 안에서 `.gz` 보관본으로 확인했고 서버에서는 실행해 본 적이 없다.
  ```
  sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T worker sh -c 'ls -l /var/log/gyeongjung; zgrep -nE "APPLICATION FAILED|Exception|ERROR|Caused by" /var/log/gyeongjung/gyeongjung.log.*.gz | tail -40'
  ```
  - 그 로그에 `SeoulApiProperties failed`와 `Property: seoul.api.key`(`Value: ""`)가 있으면 운영 설정이 실시간 소스를 켰는데 서버 `.env`의 `SEOUL_KEY`가 없거나 비었다. 롤백으로 지금은 이전 버전이 돌고 있으니, 키를 넣고(`docs/deploy.md`의 "서울 API 키") **실패한 커밋**을 `tag`에 넣어 다시 배포한다. `Reason`은 언어 설정에 따라 달라서(로컬은 "공백일 수 없습니다") 속성 이름으로 찾는다. 키 값은 비었을 때만 실패하므로 로그에 실제 키가 나오지 않는다.
  - `HolidayApiProperties failed`와 `Property: holiday.api.key`가 있으면 같은 이유로 `HOLIDAY_KEY`가 없는 것이다. `docs/deploy.md`의 "특일 API 키"대로 넣고 같은 방법으로 다시 배포한다.
  - `KricApiProperties failed`와 `Property: kric.api.key`가 있으면 `KRIC_KEY`가 없는 것이다. `docs/deploy.md`의 "KRIC API 키"대로 한다.
- **"nginx가 unhealthy다" 또는 "nginx가 시간 안에 healthy가 되지 않았다"**: 새 설정으로 nginx가 뜨지 못했다(#61부터 배포가 기다린다). 롤백으로 이전 설정의 nginx가 다시 떠 있어서 `docker compose logs nginx`에는 실패한 컨테이너의 로그가 없다. 배포가 롤백 전에 실패한 nginx의 마지막 50줄을 남기므로 **배포 워크플로 로그의 "nginx 로그(마지막 50줄)"** 아래에서 `emerg`를 찾고, 서버 `.env` 값(`AOP_VERIFY` 등)과 인증서 볼륨처럼 CI가 못 보는 것부터 본다.
- **"스모크" 아래에 `FAIL` 줄이 있다**: worker는 시작했는데 스모크의 검사 하나가 실패한 것이다(예: Prometheus 타깃). 이 경우 앱 로그에는 `APPLICATION FAILED`가 없다. 배포 워크플로 로그의 `스모크 (n/m)` 아래 `FAIL` 줄과 `ops/smoke.sh`를 본다.
  - `FAIL 수집을 한 번도 하지 않았다`: 새 worker가 운행 시간인데 서울을 부르지 않았다. 다른 worker가 수집 잠금을 쥐고 있거나(`다른 worker가 수집 잠금을 쥐고 있어 대기한다`) 폴링이 시작되지 않은 것이다.
  - `WARN 수집`은 배포를 되돌리지 않는다. 서울 장애나 하루 예산 소진이라 이전 버전도 같기 때문이다. 5분 넘게 이어지면 `수집 끊김` 알림이 온다.

## 설정 변경이 장애를 냈을 때 (#75)
`ops/`나 compose 파일을 바꾼 배포가 **성공한 뒤에** 서비스가 이상해졌을 때 설정을 되돌리는 절차다. 배포 중에 확인이 실패하면 배포가 이미지와 설정 파일을 함께 되돌리므로(종료 코드 20, #61) 이 절차가 필요 없다.

**서버에서 실행해 본 적은 없다.** 서버 파일을 맞추는 부분은 진짜 git 저장소로, 배포와 롤백은 가짜 docker로 시험했다. 처음 쓰면 막히는 곳을 이 문서에 반영한다.

1. **원인 커밋을 찾는다.** `git log --oneline -- ops/ docker-compose.yml`로 설정을 바꾼 마지막 커밋을 본다. 배포 스모크는 nginx 외의 설정 효과를 보지 않아서 배포는 성공으로 끝나고, 알림(nginx 멈춤 2분, UptimeRobot 5분, 인증서 감시의 지표 없음 10분. 설정을 읽어 정리한 값이다)이나 사람이 먼저 알아챈다.
2. **되돌린다.** 로컬에서 `git revert <커밋>`으로 되돌리는 PR을 만들어 main에 머지한다. 설정만 되돌리는 PR이라 빠르고, CI가 `nginx -t`까지 확인한다(`docs/deploy.md`의 "설정 오류를 배포 전에 막는 방법").
3. **배포한다.** 자동 배포가 켜져 있으면 머지 뒤 CI가 끝나면 저절로 배포된다. 꺼져 있으면 deploy 워크플로를 `tag`를 비워 실행한다(main을 빌드해 배포한다). 서버 저장소를 손으로 `git pull`할 필요는 없다. **`tag`에 지금 도는 커밋을 넣지 않는다.** 배포가 서버 파일을 그 커밋으로 맞추므로 잘못된 설정이 그대로 남는다. 빌드를 기다릴 수 없을 만큼 급하면 `tag`에 **원인 커밋 바로 앞의 커밋**을 넣는다. 이미지와 설정이 함께 그 커밋으로 돌아간다(ghcr에 그 커밋의 이미지가 있어야 한다).
4. **그 서비스가 다시 만들어졌는지 확인한다.** `docker compose -p gyeongjung ps <서비스>`의 가동 시간이 방금이어야 한다. 되돌린 설정을 마운트한 서비스만 다시 만들어지고 나머지는 그대로다. 도는 버전은 `docker compose -p gyeongjung ps -a -q worker`로 컨테이너를 찾고 `docker inspect -f '{{.Config.Image}}' <컨테이너> | sed 's/.*://'`로 본다(이미지 이름 전체에서 마지막 `:` 뒤의 커밋 해시만 잘라 낸다). 서버 파일의 커밋은 `sudo -H -u gyeongjung-deploy git rev-parse HEAD`다. nginx가 원인이었다면 `healthy`인지(포트 80의 `/healthz`를 본다)와 접근 로그의 상태 코드가 정상으로 돌아왔는지 본다.

- **AOP 설정이 원인이면** 위 순서보다 빠른 방법이 있다: 서버 `.env`에 `AOP_VERIFY=off`를 적고 nginx만 다시 만든다(위 "인증서와 Cloudflare 변경 절차"의 "문제가 생기면 끈다").
- **`.env` 값이 원인이면 git으로 되돌릴 수 없다.** `.env`는 저장소에 없다. 배포 사용자 권한으로 이전 값으로 고친 뒤 deploy 워크플로를 **지금 도는 커밋**을 `tag`에 넣어 실행한다(설정 파일은 그대로이고 `.env`만 다시 읽힌다). 환경변수가 바뀐 서비스만 다시 만들어진다(compose의 일반 동작이고 로컬에서 확인했다. 이 서버에서 `.env`만 바꾸고 배포한 적은 없다). worker와 backup을 손으로 `docker compose up -d`로 올리지 않는다: `APP_IMAGE`와 `BACKUP_IMAGE`가 없으면 compose가 기본 이름(`gyeongjung-server`)의 이미지를 찾다가 서버에서 빌드를 시도할 수 있다(`deploy.sh`가 이미지를 정해 `--no-build`로 올리는 이유). 이미지가 고정인 nginx(`AOP_VERIFY`)만 위 "문제가 생기면 끈다"처럼 손으로 다시 만든다. 이전 값을 적어 두는 방침은 아직 없다.
- **CI가 보지 못하는 오류**(서버 `.env`의 잘못된 값, 서버의 인증서 파일)는 배포한 뒤에야 드러나서 이 절차가 필요하다.

## 느린 쿼리와 느린 요청 찾기 (#72)
느린 쿼리를 사후에 찾는 방법이다. MySQL이 `SLOW_QUERY_SECONDS`(기본 1초)를 넘긴 쿼리를 `mysql` 컨테이너의 `/var/lib/mysql-files/slow.log`에 기록한다. 이 파일은 DB 데이터와 따로 `mysql-slowlog` 볼륨에 있고, `slowlog-rotate`가 20MB를 넘으면 `slow.log.1`, `slow.log.2`로 회전한다. 보관본은 2개까지 14일 동안만 남는다(`SLOWLOG_MAX_MB`, `SLOWLOG_KEEP`, `SLOWLOG_MAX_AGE_DAYS`로 바꾼다). 전체 약 60MB는 목표이고 **보장된 상한은 아니다**: 확인 주기(기본 5분) 사이에 기준을 넘어 자란 파일은 통째로 보관본이 되고, 복사하는 동안 임시 파일이 하나 더 생긴다. 느린 쿼리만 기록하면 5분 사이에 늘어나는 양이 풀 5개 기준 1MB 안팎이라는 추정이지만(실측 아님), 모든 쿼리를 기록하면 훨씬 넘을 수 있다. 평소처럼 느린 쿼리가 드물면 20MB에 못 미쳐서 14일이 지난 보관본만 지워진다.

아래 명령은 서버의 저장소 폴더에서 `sudo -H -u gyeongjung-deploy`를 앞에 붙여 돌린다. 로컬 MySQL로 확인했고, 최근 기록 조회와 회전 서비스 로그는 2026-12-09 서버에서도 확인했다. 실제 회전과 14일 지난 보관본 삭제는 서버에서 아직 보지 못했다. 파일은 `mysql` 사용자 소유(권한 640)지만 `docker compose exec`가 root라서 읽힌다.
- **최근 기록**: `docker compose -p gyeongjung exec -T mysql tail -n 50 /var/lib/mysql-files/slow.log`
- **가장 느린 것 5개의 시간**: `docker compose -p gyeongjung exec -T mysql sh -c "grep '^# Query_time' /var/lib/mysql-files/slow.log | sort -k3 -rn | head -5"`. 쿼리 본문은 그 시간 줄 뒤에 있으니 `tail`로 보거나 `grep -A3 'Query_time: <시간>'`으로 찾는다.
- **파일 크기와 보관본**: `docker compose -p gyeongjung exec -T mysql ls -l /var/lib/mysql-files`
- **회전 상태**: `docker compose -p gyeongjung logs --tail 20 slowlog-rotate`(회전하거나 지울 때마다 한 줄이 남는다). 지금 바로 한 번 확인시키려면 `docker compose -p gyeongjung restart slowlog-rotate`(시작하자마자 한 번 확인한다. 시험으로 확인했고 서버에서는 실행해 본 적이 없다). 돌고 있는 서비스에 `exec`로 수동 회전을 겹치지 않는다: 잠금이 없어서 같은 파일을 동시에 바꾸고 직전 보관본을 덮어쓸 수 있다.

**기준 1초는 측정 전 시작값이다.** api의 쿼리 타임아웃 계획(2초, #65)보다 낮아야 api 쿼리가 기록된다(2초 이상으로 잡으면 api 쿼리는 하나도 안 남는다). 그 안에서 1초는 2초 한도의 절반이라는 판단이고 실제 쿼리 시간으로 정한 값이 아니다. MySQL 기본값은 10초다. 폴링(#9)과 api가 돌아서 실제 시간이 모이면 분포를 보고 조정한다.
- **기준을 바꾸는 방법**: 서버 `.env`에 `SLOW_QUERY_SECONDS=<초>`를 적고 `docker compose -p gyeongjung up -d mysql`로 mysql을 다시 만든다(DB가 잠깐 멈춘다). **앱 계정으로는 `SET GLOBAL long_query_time`을 못 한다.** 로컬에서 `ERROR 1227`(`SYSTEM_VARIABLES_ADMIN` 권한 필요)을 확인했고, 서버 root 비밀번호는 매번 임의라 쓸 수 없다. 모든 쿼리의 시간 분포를 보려면 `SLOW_QUERY_SECONDS=0`으로 잠깐 다시 만들고, 끝나면 `.env`에서 지운 뒤 **같은 명령으로 mysql을 다시 만든다**(지우기만 하면 실행 중인 mysql은 0초 기준을 계속 쓴다). 0이면 모든 쿼리가 기록되어 20MB가 빨리 차고 보관본 2개(약 60MB)만 남으며, 확인 주기 5분 사이에 20MB를 훨씬 넘길 수 있으므로 `SLOWLOG_CHECK_SECONDS`를 줄이거나 짧게만 켠다.
- **쿼리 타임아웃과의 관계(#65)**: 쿼리 타임아웃(`DB_QUERY_TIMEOUT_MS`, worker 30초, api는 2초로 덮어쓸 계획)은 오래 걸리는 쿼리를 끊고, 슬로우 로그는 끝난 쿼리의 걸린 시간을 기록한다. `KILL QUERY`로 끊긴 쿼리도 걸린 시간으로 남는 것은 로컬에서 확인했다(2초쯤에 끊은 쿼리가 `Query_time: 2.154815`로 기록됨). 앱의 쿼리 타임아웃이 같은 방식으로 끊는지는 이번에 확인하지 않았다.
- **기록이 안 보이면**: 기준을 넘는 쿼리가 없는 것이 가장 흔하다. 파일이 아예 없으면 `docker compose -p gyeongjung exec -T mysql ls -l /var/lib/mysql-files`로 확인하고, `docker compose -p gyeongjung ps slowlog-rotate`로 회전 서비스가 떠 있는지 본다.

### 느린 요청(nginx)
접근 로그의 `rt`는 요청 전체 시간이고 `urt`는 업스트림(앱)이 응답한 시간이다. 업스트림을 두 번 시도하면 `urt`에 값이 쉼표로 여러 개 나온다. 1초 이상 걸린 요청은 서버에서 `docker compose -p gyeongjung logs --no-log-prefix --since 1h nginx | grep -E ' rt=[1-9][0-9]*\.'`로 찾는다(정규식은 실제 로그 형식의 예시 줄로 확인했고 서버에서는 실행해 본 적이 없다). `urt`가 `rt`와 비슷하면 앱이나 DB가 느린 것이므로 위의 슬로우 로그를 보고, `urt`가 작은데 `rt`가 크면 nginx와 방문자 사이가 느린 것이다.

## 복구 절차
데이터가 지워졌거나 비호환 마이그레이션을 되돌려야 할 때 쓴다. 백업 파일 이름의 시각은 UTC다.

1. **복원할 백업을 고른다.** 마이그레이션을 되돌리는 경우는 배포 직전 백업이다.
   `docker compose exec backup ls -lt /backups`
2. **파일을 꺼내 먼저 리허설한다.** 파일이 멀쩡한지와 행 수를 확인한다.
   ```
   docker compose cp backup:/backups/<파일> /tmp/restore.sql.gz
   ./ops/backup/restore-drill.sh /tmp/restore.sql.gz
   ```
3. **자동 배포를 끄고 쓰기를 멈춘다.** 저장소 변수 `AUTO_DEPLOY`를 `false`로 바꾸고, Actions에서 돌거나 대기 중인 deploy 실행을 취소한다. 취소해도 서버에서 이미 시작한 배포는 끝까지 가므로 `sudo -H -u gyeongjung-deploy sh -c 'flock -n ~/.gyeongjung/deploy.lock true && echo "배포 없음" || echo "배포 중"'`이 `배포 없음`을 보일 때까지 기다린다. worker가 멈춰 있으면 자동 배포는 도는 버전을 몰라 문서만 바뀐 머지도 전부 배포하고, 복원하는 중에 worker가 떠서 수집을 시작한다. 그다음 `docker compose stop worker api`
4. **지금 상태를 한 번 더 백업해 둔다.** 되돌릴 수 없는 작업이므로 복원 전에 보존한다.
   `docker compose exec backup /ops/backup/backup.sh`
5. **DB를 비우고 복원한다.**
   ```
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" -e "DROP DATABASE gyeongjung; CREATE DATABASE gyeongjung CHARACTER SET utf8mb4"'
   gunzip -c /tmp/restore.sql.gz | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung'
   ```
6. **확인한다.** 행 수와 Flyway 이력이 백업 시점과 같은지 본다.
   ```
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung -N -e "SELECT COUNT(*) FROM raw_position_event; SELECT version, success FROM flyway_schema_history"'
   ```
7. **공백 구간을 기록한다.** 백업 시각부터 복원이 끝난 시각까지는 수집한 이벤트가 없고 서울 API가 과거를 다시 주지 않는다. 시작 시각은 파일 이름의 UTC 시각이다.
   ```
   INSERT INTO collection_gap (started_at, ended_at, reason, created_at, updated_at)
   VALUES ('2026-11-24 01:10:00', NOW(3), 'restore-from-backup', NOW(3), NOW(3));
   ```
8. **다시 시작한다.**
   - 데이터만 복구했다면 현재 이미지 그대로: `docker compose start worker api`
   - 비호환 마이그레이션을 되돌렸다면 **이전 이미지로** 시작한다. 현재 이미지를 시작하면 복원한 DB에 문제의 마이그레이션을 다시 적용한다. 이전 태그는 서버의 `docker image ls --filter label=project=gyeongjung`에 남아 있는 것(현재와 직전)이거나 GitHub의 이전 deploy 실행 기록에서 찾는다. 그 태그로 deploy 워크플로를 `tag` 입력과 함께 실행하거나(`docs/deploy.md`의 "롤백하기"), GitHub를 쓸 수 없으면 서버에서 관리 계정으로 `sudo -H -u gyeongjung-deploy env SSH_ORIGINAL_COMMAND='deploy <이전 태그>' /opt/gyeongjung/ops/ssh-deploy.sh ghcr.io/<소유자>`를 실행한다. 워크플로 배포와 같은 락과 감사 로그를 거치므로 다른 배포가 진행 중이면 종료 코드 11로 거절된다(`deploy.sh`를 직접 부르지 않는다). 서버 설정 파일도 그 태그의 커밋으로 돌아간다(#61). 이 스크립트는 배포 직전 백업을 한 번 더 만들고 이미지를 받아 교체한 뒤 확인한다. 3번에서 worker를 멈춰 둔 상태라 실패해도 되돌릴 이전 버전이 없다(종료 코드 30)는 점에 유의한다.

   시작한 뒤 `./ops/smoke.sh`로 상태를 확인한다.
9. **꺼낸 파일을 지운다.** `rm /tmp/restore.sql.gz` (실제 데이터가 들어 있다)

## 인증서와 Cloudflare 변경 절차 (#39)
서버 파일을 바꾸는 변경은 저장소 PR, 관리 계정의 서버 저장소 갱신(`git pull`), 배포 순서다. 설정 파일만 바뀐 배포는 그 서비스만 다시 만든다(`docs/deploy.md`의 "설정 파일만 바뀐 배포"). 아래 `docker compose` 명령은 서버의 저장소 폴더에서 위 머리말대로 `sudo -H -u gyeongjung-deploy`를 앞에 붙여 돌린다. 대역 비교와 포트 확인(`curl`, `diff`, `nc`)은 `sudo`를 붙이지 않는다. `sudo`는 프로세스 치환(`<(...)`)에 쓰이는 파일 설명자를 닫아서(sudoers의 `closefrom` 기본값) `diff`가 입력을 열지 못한다.

### 서버 인증서를 교체(수동 갱신)한다
언제: 갱신 실패 알림 뒤에 원인을 고쳤을 때, Cloudflare 토큰을 바꾼 뒤에 확인할 때, 갱신 경로를 점검할 때. 2026-12-02에 서버에서 같은 순서로 확인했다.
1. 시험(인증서를 바꾸지 않는다, 스테이징 서버, 배포 훅은 돌지 않는다): `docker compose -p gyeongjung exec -T certbot-renew certbot renew --dry-run`. 모두 성공으로 끝나면 DNS 검증 경로가 된다.
2. 교체(운영 발급 1회를 쓴다. Let's Encrypt는 같은 이름을 7일에 5번까지): `docker compose -p gyeongjung exec -T certbot-renew certbot renew --force-renewal`.
3. 확인(배포 훅 → `tls-certs` 볼륨 → nginx 재로드 → 만료 감시 순서). **볼륨의 파일이 certbot의 최신 인증서와 같은지를 직접 비교하는 것이 핵심**이고 나머지는 보조다. certbot은 훅을 돌리기 전에 새 인증서를 저장하므로 훅이 볼륨에 넣지 못해도 `certbot certificates`와 아래 만료일은 새 값처럼 보인다.
   - 2번 명령의 출력 끝에 훅의 `인증서를 볼륨에 넣었다: ... (nginx 재로드는 따로 한다)`가 있다. 훅 출력은 `exec`를 실행한 그 화면에 나오고 `docker compose logs`에는 나오지 않는다(`logs`는 컨테이너의 주 명령인 12시간마다 도는 자동 갱신 루프의 출력만 보여 준다). 출력을 놓쳤다고 2번을 다시 하지 않는다(같은 이름은 7일에 5번까지). 아래 비교로 본다.
   - **볼륨이 최신 인증서와 같은지 비교한다**(갱신 루프가 매 주기에 쓰는 것과 같은 `cmp` 비교, 2026-12-07에 로컬의 같은 certbot 이미지에서 같음, 체인이 옛것, 키가 옛것, 볼륨이 빔 네 경우를 돌려 확인함). `<도메인>`은 `docker compose -p gyeongjung exec -T certbot-renew certbot certificates`에 나오는 인증서 이름(`api.<도메인>`)이다:
     ```
     docker compose -p gyeongjung exec -T certbot-renew sh -c 'cmp -s /etc/letsencrypt/live/api.<도메인>/fullchain.pem /certs/fullchain.pem && cmp -s /etc/letsencrypt/live/api.<도메인>/privkey.pem /certs/privkey.pem && echo "볼륨이 최신 인증서와 같다" || echo "다르다: 훅이 볼륨에 넣지 못했다"'
     ```
     "다르다"이면 `docker compose -p gyeongjung restart certbot-renew`로 갱신 컨테이너를 다시 시작한다. 시작하자마자 이 비교를 하고 다르면 다시 넣는다. 넣지 못하면 알림이 오고 원인은 위 "새 인증서는 받았지만 볼륨에 넣지 못했다"로 본다. 갱신 컨테이너가 돌고 있으면 다음 주기(12시간 안)에도 스스로 알리지만, 거짓 통과를 보고 멈추지 않도록 여기서 직접 본다.
   - nginx가 파일 변경을 보고 재로드한 기록이 있다(최대 `CERT_RELOAD_INTERVAL`, 기본 600초 뒤): `docker compose -p gyeongjung logs --since 15m nginx`에 "인증서 파일이 바뀌어 nginx를 재로드했다". **15분 안에 앞선 교체가 없었을 때만** 이번 교체의 증거다(있었다면 그 기록일 수 있다).
   - 보조: `docker compose -p gyeongjung exec -T certbot-renew certbot certificates`의 만료일이 새 값이다. 이 값은 certbot이 저장한 기록이라 훅이 실패해도 새 값이다.
   - 보조: 서버가 내주는 인증서의 남은 일수는 위 "서버 인증서 만료가 14일 이내"의 `blackbox` 조회로 본다(교체 직후 약 90일). 같은 날 발급된 인증서끼리는 구별되지 않는다.

### Cloudflare 대역 목록을 갱신한다
언제: 월 1회 비교에서 차이가 나올 때, Cloudflare가 대역 변경을 알렸을 때. 지금 목록은 2026-12-03에 Cloudflare 공개 목록과 같았다(IPv4 15개, IPv6 7개).
- **비교**(읽기 전용, `sudo` 없이 저장소가 있는 곳에서): `list=$(curl -fsS https://www.cloudflare.com/ips-v4/) && [ -n "$list" ] && diff <(printf '%s\n' "$list" | sort) <(grep -E '^\s*set_real_ip_from' ops/nginx/nginx.conf | awk '{print $2}' | tr -d ';' | grep -v ':' | sort)`. **출력이 없고 종료 코드가 0이면 같다.** `curl: ...` 오류가 나오면 목록을 받지 못한 것이라 비교하지 않았다(받지 못한 채 비교하면 기존 대역이 모두 사라진 것처럼 보인다). 2026-12-03에 정상, 호스트 오류(종료 코드 6), HTTP 404(종료 코드 56)를 모두 로컬에서 돌려 확인했다. IPv6는 `https://www.cloudflare.com/ips-v6/`와 `grep ':'`(`grep -v ':'` 대신)로 같은 방식으로 비교한다.
- **세 곳을 같이 맞춘다**: `ops/nginx/nginx.conf`의 `set_real_ip_from`(IPv4와 IPv6, 지금 22개), `ops/nginx/test/verify.sh`의 `expected_trust`(같은 목록, 정확히 비교한다), 오라클 보안 목록의 우리 8443 규칙(대역마다 하나, IPv4 15개이고 IPv6는 넣지 않았다).
- **순서**: ① 저장소에서 `nginx.conf`와 `verify.sh`를 같이 고치고 `ops/nginx/test/verify.sh`를 통과시켜 PR로 머지한다. ② 오라클 보안 목록에 **새 대역의 8443 규칙을 먼저 추가**한다. ③ 서버 저장소를 갱신하고 배포한다(nginx가 다시 만들어지고 몇 초 이내로 끊긴다). ④ 배포가 끝난 뒤에 사라진 대역의 8443 규칙을 지운다. 새 규칙을 먼저 넣고 옛 규칙을 나중에 지워야 그 사이에 Cloudflare 일부 지점의 요청이 막히지 않는다(이 순서의 이유는 추론이고 직접 시험하지 않았다).
- 오라클 보안 목록은 같은 서버의 이웃(모각작)과 공유한다. **우리 8443 규칙만 추가하거나 지우고 기존 이웃 규칙은 바꾸지 않는다.** 콘솔의 메뉴 이름은 이 문서가 확인한 것이 아니다.
- 확인: 아래 "포트와 Origin Rule을 점검한다".

### 포트와 Origin Rule을 점검한다
- **Origin Rule**: Cloudflare 대시보드의 규칙 > Origin Rules에서 "api 호스트는 8443 포트로 전달"이 활성이고, 조건이 호스트가 `api.<도메인>`, 대상 포트가 8443인지 본다. 규칙이 없거나 꺼져 있으면 요청이 서버의 443(이웃)으로 가서 우리 응답이 아니다.
- **연결 확인**: 서버 밖에서 `curl -s https://api.<도메인>/healthz`가 `ok`이면 Cloudflare, 8443, nginx가 이어진 것이다(nginx가 직접 답하므로 api가 없어도 `ok`다).
- **우리 포트가 밖에서 닫혀 있는지**(서버 밖의 PC에서, Cloudflare가 아닌 주소에서): `for p in 8443 8088 8081 3000 9091; do nc -zw3 <서버 공개 IP> $p && echo "$p 열림(점검)" || echo "$p 닫힘(정상)"; done`. 서버의 22, 80, 443, 8080은 SSH와 이웃이 쓰는 포트라서 열려 있어도 정상이다(우리 것이 아니다). 서버 공개 IP는 이 저장소에 적지 않는다.
- **서버 안에서**: `ss -tln`에서 우리 포트는 `0.0.0.0:8443`과 로컬 전용 `127.0.0.1:3000`, `127.0.0.1:8088`, `127.0.0.1:9091`이다.
- **호스트 방화벽은 Docker가 공개한 포트를 걸러 주지 않는다**(2026-12-03 확인: nat의 `DOCKER` 체인이 8443을 컨테이너로 넘겨 `INPUT` 체인을 거치지 않는다). 8443을 지키는 것은 오라클 보안 목록뿐이라서 그 목록을 바꿀 때는 위 주의를 지킨다.

### 클라이언트 인증서(Authenticated Origin Pulls)를 켜고 관리한다
- **무엇을 막나**: 오라클 보안 목록은 8443을 Cloudflare 대역에서 온 연결만 받게 하는데 이 대역은 Cloudflare 고객 모두가 공유한다. 다른 고객이 자기 영역을 이 서버로 향하게 하면 우리 영역의 보호(WAF, 속도 제한 규칙)를 거치지 않고 nginx에 닿는다. 그래서 우리 영역의 Cloudflare만 내미는 클라이언트 인증서(영역 단위 AOP, 우리 CA가 서명)를 nginx가 요구한다. 서버에는 CA의 공개 인증서(`ops/nginx/origin-pull-ca.pem`)만 있고 **클라이언트 인증서의 개인 키는 서버에 두지 않는다.** 앱 자체의 보안은 아니고, 우회 요청에도 nginx의 IP별 속도 제한과 동시 연결 제한은 그대로 걸린다.
- **모드**(`AOP_VERIFY`, 기본값은 `docker-compose.yml`, 서버 `.env`가 우선): `on`은 인증서가 없거나 믿는 CA의 것이 아니면 400, `optional`은 인증서가 **없는** 연결만 받고(내밀었는데 믿는 CA의 것이 아니면 400) 결과를 접근 로그에 남기며, `off`는 확인하지 않는다. TLS 연결에만 적용되므로 포트 80(운영자 접속과 Docker 헬스체크)은 영향이 없다. 값이 잘못되면 nginx가 뜨지 않는다.
- **처음 켜는 순서** (잘못되면 `api` 전체가 거절되므로 `optional`로 먼저 확인한다):
  1. 로컬에서(서버가 아님) 인증서를 만든다:
     ```
     bash ops/tls/make-origin-pull-cert.sh ~/gyeongjung-aop
     ```
     폴더는 저장소 밖이어야 하고 비어 있어야 한다(기존 키를 덮어쓰지 않는다). 출력에 CA와 클라이언트 인증서의 SHA256 지문과 만료일이 나온다(클라이언트 인증서는 기본 730일, CA는 3650일). macOS 기본 openssl(LibreSSL 3.3.6)로도 같은 인증서가 만들어진다(2026-12-07, OpenSSL 3으로 확장과 검증을 확인). 개인 키(`ca.key`, `client.key`)는 이 폴더 밖과 저장소와 채팅에 두지 않는다.
  2. `ca.pem`만 `ops/nginx/origin-pull-ca.pem`으로 복사해 PR로 머지하고, 서버에서 `git pull` 뒤 배포한다. 설정 파일 해시(#63)로 nginx만 다시 만들어진다. **기본값이 `on`이라 새 환경에서는 Cloudflare에 인증서를 올리기 전에 배포하면 `api`가 전부 400이 된다.** 그래서 처음에는 서버 `.env`에 `AOP_VERIFY=optional`을 먼저 적고(편집 방법은 아래 "문제가 생기면 끈다") 5번에서 확인한 뒤 `on`으로 올린다. 이 서버는 기본값이 `optional`이던 1단계(2026-12-08)로 거쳤다.
  3. Cloudflare Notifications에서 AOP 인증서 만료 알림을 켠다(공식 문서: 만료 30일 전과 14일 전에 알림이 간다). 알림 이름은 문서에 적혀 있지 않으니 화면에서 찾는다. 도착하는지는 확인한 적이 없다.
  4. Cloudflare에 `client.pem`과 `client.key`를 올리고 영역 단위 AOP를 켠다. API 토큰(권한 `SSL and Certificates Write`, 이 영역으로 제한)은 **로컬 터미널에 직접 입력하고 채팅, 저장소, 서버에 남기지 않으며** 끝나면 지운다. 공식 API 참조의 호출은 `POST /zones/{zone_id}/origin_tls_client_auth`(본문 `certificate`, `private_key`)와 `PUT /zones/{zone_id}/origin_tls_client_auth/settings`(본문 `{"enabled": true}`)이고 대시보드(Origin Server > Authenticated Origin Pulls > Zone-level)로도 된다. 공식 문서에는 인증서를 여러 개 올릴 수 있는지, 올리면 기존 것을 대체하는지가 적혀 있지 않으므로 하나만 올린다.
  5. `optional`에서 확인한다. Cloudflare를 거쳐 api 주소의 `/` 같은 경로를 한 번 요청한 뒤(`/healthz`는 접근 로그를 끄므로 쓸 수 없다) 서버에서:
     ```
     docker compose -p gyeongjung logs --since 10m nginx | grep -o 'cvr=[0-9-]* cv=[A-Za-z]*' | sort | uniq -c
     ```
     Cloudflare를 거친 요청은 모두 `cv=SUCCESS`이고 `cvr`는 클라이언트 인증서의 남은 일수여야 한다. `cv=NONE`은 인증서 없이 온 연결(서버 안의 직접 접속 등), `cv=FAILED`는 믿는 CA의 것이 아닌 인증서다.
  6. `on`으로 올린다. **새 환경은 2번에서 `.env`에 적은 `AOP_VERIFY=optional`이 기본값보다 우선하므로, 5번 확인이 끝나면 그 줄을 지우거나 `AOP_VERIFY=on`으로 바꾸고**(편집 방법은 아래 "문제가 생기면 끈다"와 같다) `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung up -d nginx`로 nginx를 다시 만든다. 그러지 않으면 기본값을 `on`으로 바꾼 배포를 해도 `optional`로 남는다(2026-12-09 `docker compose config`로 확인함: `.env`에 `optional`이 있으면 기본값이 `on`이어도 `optional`로 해석되고, 줄이 없으면 `on`이다). 이 서버는 `optional`로 Cloudflare 경유 요청 8건이 모두 `cv=SUCCESS`(`cvr=728`)인 것을 확인한 뒤 기본값을 `${AOP_VERIFY:-on}`으로 바꾼 PR로 올렸다. 이 서버는 1단계를 기본값으로 거쳤으니 `.env`에 이 줄이 없어야 한다(`sudo -u gyeongjung-deploy grep AOP_VERIFY /opt/gyeongjung/.env`가 출력 없음이면 맞다). (같은 PR에서 `ops/nginx/test/verify.sh`와 `NginxTemplateVariablesTest`가 기대하는 기본값도 고쳤다). 확인: 서버에서 인증서 없이 `curl -sk -o /dev/null -w '%{http_code}\n' https://127.0.0.1:8443/healthz`가 400이고, 서버 밖에서 `https://api.<도메인>/healthz`는 200이며 api로 가는 경로는 올리기 전과 같은 응답(api가 아직 없으면 502)이어야 한다. Cloudflare가 우리 인증서를 내밀어야만 통과하므로 이 응답이 "인증서가 있으면 통과한다"의 증거이고, 서버 안에서 인증서를 내밀어 보려면 개인 키를 서버에 올려야 해서 하지 않는다.
- **문제가 생기면 끈다**: 서버 `.env`에 `AOP_VERIFY=off`를 적고 `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung up -d nginx`로 nginx만 다시 만든다. **`.env`는 배포 사용자 소유에 권한 600이라 `ubuntu`로는 읽지도 고치지도 못한다.** `echo 'AOP_VERIFY=off' | sudo -u gyeongjung-deploy tee -a /opt/gyeongjung/.env > /dev/null`로 한 줄을 덧붙인다(**`-a`가 빠지면 파일 전체를 덮어쓴다**). 서버에는 `nano`가 없다. 이미 `AOP_VERIFY` 줄이 있어도 덧붙이면 마지막 줄이 쓰인다(로컬 compose에서 확인, `docs/deploy.md`의 "`.env`에 값을 넣는 방법"). `.env`의 값이 기본값보다 우선한다. `optional`은 Cloudflare가 인증서를 **내밀지 않을 때**(영역의 AOP가 꺼진 경우 등)만 풀어 준다. 내민 인증서가 만료됐거나 믿는 CA의 것이 아니면 `optional`에서도 400이라 `off`여야 한다(2026-12-08 로컬 nginx에서 만료된 클라이언트 인증서가 `optional`은 400, `off`는 200임을 확인함). **nginx가 `on`인 동안에는 Cloudflare의 영역 AOP 토글을 끄거나 인증서를 지우면 안 된다.** Cloudflare가 인증서를 내밀지 않아 `api`가 전부 400이 된다. 순서는 항상 서버를 `off`(또는 `optional`)로 내린 뒤 Cloudflare를 바꾼다. 손으로 `up -d`를 쓰면 설정 해시 환경변수가 없어 nginx가 다음 배포에서 한 번 더 다시 만들어진다(`docs/deploy.md`의 "설정 파일만 바뀐 배포"). 되돌린 뒤 원인(클라이언트 인증서 만료, Cloudflare 쪽 AOP가 꺼짐 등)을 찾는다.
- **만료 감시**: 클라이언트 인증서가 만료되면 Cloudflare에서 nginx로 가는 요청이 모두 거절된다. 이 인증서는 서버 밖의 Cloudflare가 내밀어서 서버의 blackbox로는 볼 수 없고 Grafana 알림도 없다. 대신 ① Cloudflare의 만료 알림(30일 전, 14일 전) ② 서버에서 Cloudflare가 실제로 내미는 인증서의 남은 일수를 접근 로그로 본다(월 1회 정기 점검, 60일 미만이면 교체):
  ```
  docker compose -p gyeongjung logs --since 1h nginx | grep -o 'cvr=[0-9]*' | sort -u
  ```
  로그 기반 자동 알림은 로그 모니터링(#73)에서 다룬다.
- **교체**: 새 CA와 새 클라이언트 인증서를 위 1번처럼 새 폴더에 만든다. `ops/nginx/origin-pull-ca.pem`에 **새 `ca.pem`을 옛 것 뒤에 이어 붙여** 두 CA를 함께 믿게 하고 PR로 배포한다(nginx는 이어 붙인 파일의 CA를 모두 믿는다. 2026-12-07 로컬 nginx로 두 CA의 클라이언트는 200, 번들에 없는 CA와 인증서 없음은 400임을 확인했다. 이 PR에서 `OriginPullCaFileTest`의 "인증서 하나만" 기대를 둘로 고친다). 그다음 Cloudflare에 새 클라이언트 인증서를 올린다. Cloudflare가 인증서를 동시에 여러 개 갖는지, 교체하는 순간 끊기는지는 공식 문서에 없으므로 처음 교체할 때 위 5번 로그(`cvr`가 새 값으로 바뀌고 `cv=SUCCESS`)로 확인한다. 모두 새 인증서로 바뀌면 옛 CA를 파일에서 지운다. 어긋나면 위 "문제가 생기면 끈다".

### 서버의 Grafana에 접속하고 웹훅을 시험한다
- Grafana는 서버의 `127.0.0.1:3000`이라 SSH 터널로 접속한다. **로컬 개발 스택이 3000번을 쓰면 `localhost:3000`은 로컬 Grafana다**(알림 엔진이 꺼져 있어 Alerting 메뉴가 없다). 다른 로컬 포트로 연다: `ssh -L 13000:127.0.0.1:3000 <관리 계정>@<서버>` 뒤에 `http://localhost:13000`.
- **환경변수 웹훅 시험**(Grafana 13, 2026-12-03 서버에서 확인: 응답 `success`, Discord 도착). 이 요청은 컨테이너의 `$DISCORD_WEBHOOK_URL`로 새 연동을 만들어 보내므로 **그 웹훅이 Grafana의 Discord 발송으로 동작하는지**를 확인하고, 저장된 연락 지점의 설정(제목 형식 등)은 쓰지 않는다. 저장된 연동의 `uid`만 주는 방식은 저장된 웹훅 주소를 가져오지 못해 실패한다(Grafana 13.0.2 로컬에서 확인: `could not find webhook url property in settings`). 저장된 연락 지점은 같은 환경변수에서 프로비저닝되어 보통 같은 값이고, 저장된 연락 지점이 실제로 동작하는지는 아래의 규칙이 울리는 시험으로 확인한다. 화면 대신 컨테이너 안에서 환경변수로 요청을 만들고 표준 입력으로 넘겨서 웹훅 주소가 명령, 화면, 프로세스 목록에 나타나지 않는다. prod 채널로 `TestAlert`가 가므로 의도해서 한다(`docs/deploy.md`의 "시험과 점검에서 prod 디스코드 채널로 테스트 메시지를 보내지 않는다"의 예외다):
  ```
  docker compose -p gyeongjung exec -T grafana sh -c 'printf "{\"integration\":{\"type\":\"discord\",\"settings\":{\"url\":\"%s\"}}}" "$DISCORD_WEBHOOK_URL" | curl -s -u "admin:$GF_SECURITY_ADMIN_PASSWORD" -H "Content-Type: application/json" -X POST http://127.0.0.1:3000/apis/notifications.alerting.grafana.app/v1beta1/namespaces/default/receivers/ZGlzY29yZA/test -d @-'
  ```
  `ZGlzY29yZA`는 연락 지점 이름 `discord`를 base64url로 인코딩한 값이다. Grafana 13에서 옛 시험 주소(`/api/alertmanager/grafana/config/api/v1/receivers/test`)는 제거됐다. 이 시험은 `[환경]` 제목 형식을 쓰지 않는다. 오류 출력에 웹훅 주소(`discord.com/api/webhooks/...`)가 보이면 토큰 부분을 가리고 공유한다.
- 규칙이 실제로 조건을 만나 울려서 Discord로 가는 경로는 서버 작업 트리에서만 규칙의 기준과 `for`를 바꿔 같은 태그로 재배포하고 되돌리는 방식으로 2026-12-03에 확인했다(절차와 결과는 이슈 #63).

## 정기 점검 (월 1회)
- `docker compose exec backup ls -lt /backups | head`로 정기 백업이 6시간 간격으로 쌓이는지 본다.
- 가장 최근 백업으로 `restore-drill.sh`를 돌려서 복원과 마이그레이션 적용이 되는지 본다.
- `OFFSITE_URL`이 설정돼 있다면 서버 밖 저장소에도 최근 파일이 있는지 본다.
- Cloudflare 대역 목록이 바뀌지 않았는지 비교한다(위 "Cloudflare 대역 목록을 갱신한다"의 비교 명령, 출력이 없으면 같다). 우리 포트가 밖에서 닫혀 있는지도 분기마다 본다(위 "포트와 Origin Rule을 점검한다").
- `docker compose -p gyeongjung exec certbot-renew certbot certificates`로 서버 인증서의 만료일을 본다. 만료까지 30일 안쪽인데 갱신되지 않았다면 알림이 오기 전에 원인을 찾는다.
- 클라이언트 인증서(Authenticated Origin Pulls)의 남은 일수를 본다(위 "클라이언트 인증서(Authenticated Origin Pulls)를 켜고 관리한다"의 만료 감시 명령). 60일 미만이면 교체한다.
- **서버 밖 버킷**: 오라클 콘솔의 버킷 객체 목록에서 14일보다 오래된 객체가 없는지(수명 주기 규칙이 실제로 지우는지)와 로그인 없이 버킷 주소로 접근하면 거부되는지(404, 2026-11-29에 확인함)를 본다. 이 익명 접근 점검은 "서버 밖 백업"의 ③과 같다. 규칙을 2026-12-23에 30일에서 14일로 줄였고, 다음 날 14일 지난 객체가 지워진 것을 확인했다. 삭제는 몇 시간 늦을 수 있다.
- **디스크**: `df -h /`와 `sudo -H -u gyeongjung-deploy docker system df`로 사용량을 본다. 기준과 조치는 `disk-low` 절이고 우리 이미지와 볼륨만 본다(서버 전체를 정리하는 명령은 이웃 서비스까지 지울 수 있어 쓰지 않는다, `NoGlobalPruneTest`).
- **인증서와 도메인**: Universal SSL의 첫 실제 갱신(2027-01-30 이후, 만료 2027-03-01 전)을 확인한다. 서버 인증서의 첫 자연 갱신은 현재 인증서 만료(2027-03-02 12:20 UTC)의 30일 전부터 시도하고 갱신 컨테이너가 12시간마다 확인하므로 한국 시각 2027-01-31 밤 무렵이다(컨테이너를 다시 만들면 시각이 달라질 수 있다). 그날 서버에서 확인한다: 갱신 컨테이너 로그에 `Renewing an existing certificate`와 `Hook 'deploy-hook' ran`, 이어 nginx 로그의 `인증서 파일이 바뀌어 nginx를 재로드했다`, `certbot certificates`의 일련번호 변경과 만료일 연장(약 90일, 2027-02-10부터는 64일). 실패 알림이 와도 같은 점검으로 원인을 본다. 도메인은 만료 2027-12-01이고 무료 갱신은 2027-08-03부터다.
- **안 쓰는 리소스**: 오라클 콘솔에서 연결되지 않은 볼륨, 부트 볼륨 백업(스냅샷), 예약된 고정 IP가 남아 있지 않은지 본다(무료 범위는 볼륨 합쳐서 200GB, 백업 5개). Docker는 우리 라벨의 볼륨과 이미지만 본다(`sudo -H -u gyeongjung-deploy docker volume ls --filter label=com.docker.compose.project=gyeongjung`).
- **수집기 SLO (2주마다)**: "수집기 SLI와 SLO"의 식 1과 2를 아래처럼 날짜별로 돌리고 식 3도 돌려, 목표에 못 미친 날과 이유를 `docs/ops-log.md`에 적는다. 16:00Z는 KST 01:00이라 값 하나가 운행일 하루다.
  `docker compose -p gyeongjung exec -T prometheus promtool query range --start=<14일 전 날짜>T16:00:00Z --end=<어제 날짜>T16:00:00Z --step=24h http://localhost:9090 '<식>'`
- **비용**: 오라클 콘솔의 비용 분석에서 이번 달 비용이 `docs/deploy.md`의 "비용 관리" 비용표와 맞는지, 예산 알림이 설정돼 있는지 본다. ghcr의 오래된 태그는 그 절의 규칙대로 정리한다.
