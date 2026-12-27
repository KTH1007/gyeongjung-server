#!/usr/bin/env bash
# 배포 직후 스모크 검사. 하나라도 실패하면 종료 코드 1로 끝난다.
set -uo pipefail

cd "$(dirname "$0")/.."

# 서버에서는 같은 호스트의 다른 서비스가 9090을 쓸 수 있어서 우리 compose가 실제로 연 포트를 물어본다.
# 서비스가 없거나 포트를 공개하지 않았으면 빈 값이나 "invalid IP:0"이 나와서 기본 포트를 쓴다.
prometheus_address=$(docker compose port prometheus 9090 2>/dev/null)
address_pattern='^(\[[0-9a-fA-F:]+\]|[0-9.]+):[1-9][0-9]*$'
[[ $prometheus_address =~ $address_pattern ]] || prometheus_address=localhost:9090
PROMETHEUS_URL=${PROMETHEUS_URL:-http://$prometheus_address}
EXPECTED_PROFILE=${EXPECTED_PROFILE:-}
GRAFANA_URL=${GRAFANA_URL:-http://localhost:3000}
EXPECTED_ALERT_RULES=${EXPECTED_ALERT_RULES:-0}
failures=0
warnings=0

pass() { echo "  OK   $1"; }
fail() { echo "  FAIL $1"; failures=$((failures + 1)); }
warn() { echo "  WARN $1"; warnings=$((warnings + 1)); }

# 연결만 받고 응답하지 않는 worker에서 cat이 영원히 기다리면 이후 검사와 실패 집계가 실행되지 않는다.
# exec cat으로 bash를 대체해야 timeout이 cat의 부모가 되어 시간 초과 뒤 좀비가 PID 1(JVM)에 남지 않는다.
worker_get() {
    docker compose --profile app exec -T worker timeout 5 bash -c \
        "exec 3<>/dev/tcp/127.0.0.1/8081 && printf 'GET $1 HTTP/1.0\r\n\r\n' >&3 && exec cat <&3"
}

# 이름이 같은 지표의 값을 모두 더한다. 아직 값이 없으면(NaN) 0으로 본다.
metric_sum() { # 지표 이름
    awk -v name="$1{" 'index($0, name) == 1 && $NF != "NaN" { sum += $NF } END { printf "%.0f", int(sum) }' <<< "$metrics"
}

# grep -q는 찾자마자 끝나서 docker가 SIGPIPE로 실패하고, pipefail 때문에 못 찾은 것으로 읽힌다.
budget_exhausted() {
    docker compose --profile app logs --no-color --since 24h worker 2>/dev/null | grep "하루 호출 예산" > /dev/null
}

# 이전 버전으로 되돌려도 나아지지 않는 상황(서울 장애, 예산 소진)은 경고만 한다.
check_collector() {
    local utc_time now metrics calls age
    utc_time=$(date -u +%H%M)
    now=$(date -u +%s)
    # KST 01:00~05:00. 앱의 수집 시간표와 같은지는 SmokeCollectorCheckTest가 확인한다.
    if [ "$utc_time" -ge 1600 ] && [ "$utc_time" -lt 2000 ]; then
        echo "  SKIP 수집하지 않는 시간이다"
        return
    fi

    # Prometheus에는 배포 직후에 이전 worker의 값이 남아 있어서 worker에서 직접 읽는다.
    metrics=$(worker_get /actuator/prometheus 2>/dev/null)
    if ! grep -q '^collector_poll_total{' <<< "$metrics"; then
        fail "수집 지표를 읽지 못했다"
        return
    fi
    calls=$(metric_sum collector_poll_total)
    age=$((now - $(metric_sum collector_last_success_timestamp_seconds)))

    if [ "$age" -le 120 ]; then
        pass "수집 (마지막 성공 ${age}초 전)"
    elif [ "$calls" -gt 0 ]; then
        warn "수집: 서울을 ${calls}번 불렀지만 최근 120초 안에 성공이 없다"
    elif budget_exhausted; then
        warn "수집: 하루 호출 예산을 다 써서 부르지 않는다"
    else
        fail "수집을 한 번도 하지 않았다"
    fi
}

echo "[1] worker /actuator/health"
if worker_get /actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
    pass "health UP"
else
    fail "health가 UP이 아니다"
fi

echo "[2] Prometheus 타깃"
# 작업 이름과 떠 있어야 하는 수. api의 수는 compose의 복제본 수다.
for target in worker:1 api:2 node:1 prometheus:1; do
    job=${target%:*}
    expected=${target#*:}
    # 떠 있는 것이 없으면 결과가 비어서 0으로 읽는다.
    count=$(curl -fsS -m 5 "$PROMETHEUS_URL/api/v1/query" --data-urlencode "query=count(up{job=\"$job\"} == 1)" 2>/dev/null \
        | python3 -c 'import sys,json; r=json.load(sys.stdin)["data"]["result"]; print(r[0]["value"][1] if r else 0)' 2>/dev/null)
    if [ "$count" = "$expected" ]; then
        pass "$job up (${count}개)"
    else
        fail "$job 타깃이 up이 아니다 (${count:-조회 실패}/${expected})"
    fi
done

if [ -n "$EXPECTED_PROFILE" ]; then
    echo "[3] 활성 프로필"
    if worker_get /actuator/info 2>/dev/null | grep -q "\"profiles\":\[\"$EXPECTED_PROFILE\"\]"; then
        pass "프로필 $EXPECTED_PROFILE"
    else
        fail "프로필이 ${EXPECTED_PROFILE}가 아니다"
    fi
fi

# 비밀번호를 명령 인자로 넘기면 서버의 다른 사용자가 프로세스 목록에서 본다. curl 설정 형식이라 역슬래시와 따옴표를 이스케이프한다.
grafana_login() {
    local escaped=${1//\\/\\\\}
    printf 'user = "admin:%s"\n' "${escaped//\"/\\\"}"
}

if [ "$EXPECTED_ALERT_RULES" -gt 0 ]; then
    echo "[4] Grafana 알림 규칙"
    # compose는 .env를 읽어도 부모 셸의 환경변수로 내보내지 않아서, 없으면 실행 중인 grafana가 쓰는 값을 가져온다.
    password=${GRAFANA_ADMIN_PASSWORD:-$(docker compose exec -T grafana printenv GF_SECURITY_ADMIN_PASSWORD 2>/dev/null)}
    if [ -z "$password" ]; then
        fail "Grafana 관리자 비밀번호를 얻지 못했다 (GRAFANA_ADMIN_PASSWORD를 설정하거나 grafana 컨테이너를 띄운다)"
    elif ! response=$(grafana_login "$password" \
        | curl -fsS -m 5 -K - "$GRAFANA_URL/api/v1/provisioning/alert-rules" 2>/dev/null); then
        fail "Grafana API 호출에 실패했다 (주소나 비밀번호를 확인한다)"
    else
        count=$(printf '%s' "$response" | python3 -c 'import sys,json; print(len(json.load(sys.stdin)))' 2>/dev/null || echo 0)
        if [ "$count" -ge "$EXPECTED_ALERT_RULES" ]; then
            pass "알림 규칙 ${count}개"
        else
            fail "알림 규칙이 ${count}개다 (기대 ${EXPECTED_ALERT_RULES}개 이상)"
        fi
    fi
fi

echo "[5] 수집"
check_collector

# 방문자의 요청처럼 nginx를 거쳐 api와 DB까지 확인한다. 열차가 없는 시간에도 빈 목록으로 200이 온다.
echo "[6] 공개 API"
for path in "/api/v1/stations" "/api/v1/stations/K312/trains?direction=YONGMUN"; do
    if docker compose --profile proxy exec -T nginx wget -q -T 5 -O /dev/null "http://127.0.0.1$path" 2>/dev/null; then
        pass "$path"
    else
        fail "$path 요청이 실패했다"
    fi
done

if [ "$failures" -eq 0 ]; then
    echo "스모크 통과 (경고 ${warnings})"
else
    echo "스모크 실패 ($failures)"
    exit 1
fi
