#!/usr/bin/env bash
# nginx 앞단 시험. 가짜 api 2개를 띄워서 라운드로빈, 장애 대응, 오류 응답, 헤더 전달, 실제 IP 복원,
# 쓰기와 읽기 요청 속도 제한, 동시 연결 제한, 공개 조회 캐시, 한도 설정(환경변수), TLS(443), 인증서 교체, /actuator 차단, 클라이언트 인증서 확인(Authenticated Origin Pulls)을 확인한다.
# 방문자 IP가 필요한 시험은 Cloudflare 대역 안의 주소를 가진 컨테이너(edge-client)가 보낸다. nginx의 신뢰 설정은 운영 그대로다.
# 하나라도 실패하면 종료 코드 1로 끝난다. KEEP=1이면 끝난 뒤에도 컨테이너를 남긴다.
set -uo pipefail

cd "$(dirname "$0")/../../.."

# compose가 파일 전체의 필수 변수를 검사하므로 이 시험에 안 쓰는 값은 더미로 채운다.
export DB_USERNAME=${DB_USERNAME:-test} DB_PASSWORD=${DB_PASSWORD:-test} GRAFANA_ADMIN_PASSWORD=${GRAFANA_ADMIN_PASSWORD:-test}
# 개발 스택(mysql 등)과 같은 프로젝트면 끝날 때 down이 개발 환경까지 내리므로 시험 전용 프로젝트 이름을 쓴다.
DC="docker compose -p gyeongjung-nginx-test -f docker-compose.yml -f docker-compose.nginx-test.yml --profile proxy"
URL=http://127.0.0.1:8088
# Cloudflare 자리의 컨테이너에서 nginx 서비스 이름으로 보낸다.
EURL=http://nginx
# TLS는 이 컴퓨터에서만 닿는 127.0.0.1:8443(시험용 compose가 연다)으로 접속하고, 시험용 도메인 이름으로 인증서 이름까지 확인한다.
SNAME=api.gyeongjung.test
SPORT=8443
# 시험이 매번 새 인증서를 만든다(유효 기간 2일, 저장소에 올리지 않는 폴더).
export TEST_CERT_DIR=${TEST_CERT_DIR:-./ops/nginx/test/certs}
CERT_DIR=$TEST_CERT_DIR
bash ops/nginx/test/make-test-cert.sh "$CERT_DIR" "$SNAME" || { echo "시험용 인증서를 만들지 못했다(호스트에 openssl 3이 필요하다)"; exit 1; }
# Authenticated Origin Pulls(#39) 시험용 CA와 클라이언트 인증서 두 벌(시험 nginx가 믿는 CA가 서명한 것, 다른 CA가 서명한 것).
# nginx에는 CA의 공개 인증서만 마운트되고(시험용 compose 파일) 개인 키는 이 컴퓨터의 시험 폴더에만 있다.
AOP_DIR=$CERT_DIR/aop
OTHER_DIR=$CERT_DIR/aop-other
bash ops/nginx/test/make-test-aop.sh "$CERT_DIR" || { echo "시험용 클라이언트 인증서를 만들지 못했다"; exit 1; }
# 한도는 운영 기본값(쓰기 초당 5건·burst 20, 읽기 초당 20건·burst 40, IP당 동시 30개, 전체 400개)보다 작게 줘서 시험이 짧게 끝나게 하고,
# 환경변수로 값이 바뀌는 것까지 함께 확인한다.
export LIMIT_WRITE_RATE=2 LIMIT_WRITE_BURST=5 LIMIT_READ_RATE=10 LIMIT_READ_BURST=40 LIMIT_CONN_PER_IP=3 LIMIT_CONN_TOTAL=5
# [12]~[17]은 클라이언트 인증서 없이 접속하므로 인증서가 없어도 받는 optional로 시작한다. 모드별 동작은 [18]이 바꿔 가며 확인한다.
export AOP_VERIFY=optional
HOLD_PIDS=""
failures=0

pass() { echo "  OK   $1"; }
fail() { echo "  FAIL $1"; failures=$((failures + 1)); }
cleanup() { release; [ "${KEEP:-0}" = 1 ] || $DC down --remove-orphans >/dev/null 2>&1; }
trap cleanup EXIT

http_status() { curl -s -m 10 -o /dev/null -w '%{http_code}' "$@" "$URL/"; }
stub_names() { for _ in $(seq 1 "$1"); do curl -s -m 10 "$URL/" | sed -n 's/^stub=\([^ ]*\).*/\1/p'; done | sort | uniq -c; }
# 접근 로그가 stdout으로 넘어오는 데 시간이 걸릴 수 있어서 잠깐 기다리며 찾는다.
log_line() {
    for _ in $(seq 1 10); do
        l=$($DC logs --no-log-prefix --since 120s nginx 2>/dev/null | grep "rid=$1" | tail -1)
        [ -n "$l" ] && { echo "$l"; return; }
        sleep 0.5
    done
}
header() { tr -d '\r' < "$1" | awk -F': ' -v k="$2" 'tolower($1)==k{print $2}'; }
ec() { $DC exec -T edge-client curl "$@"; }
# 방문자 IP를 정해서 Cloudflare 대역의 주소에서 요청한다. 믿는 주소에서 왔으므로 CF-Connecting-IP가 클라이언트 IP가 된다.
req() { ec -s -m 10 -o /dev/null -w '%{http_code}' -X "$2" -H "CF-Connecting-IP: $1" "$EURL${3:-/}"; }
# 같은 방식으로 요청해 응답 헤더를 $1 파일에, 본문을 $2 파일에 저장하고 상태 코드를 출력한다. 사용: tfull 헤더파일 본문파일 방문자IP 메서드 [경로]
tfull() {
    local raw; raw=$(mktemp); : > "$2"
    ec -s -m 10 -i -X "$4" -H "CF-Connecting-IP: $3" "$EURL${5:-/}" > "$raw"
    awk -v h="$1" -v b="$2" 'BEGIN{inb=0} !inb{print > h; if ($0 ~ /^\r?$/) inb=1; next} {print > b}' "$raw"
    awk 'NR==1{print $2}' "$1"
    rm -f "$raw"
}
# 같은 IP로 연달아 보내고 상태 코드를 한 줄에 하나씩 낸다. 사용: burst IP 메서드 횟수 [경로]
# 요청마다 docker exec를 하면 느려서 속도 제한 시험의 간격이 달라지므로 컨테이너 안에서 반복한다.
burst() { $DC exec -T edge-client sh -c "for _ in \$(seq 1 $3); do curl -s -m 10 -o /dev/null -w '%{http_code}\n' -X $2 -H 'CF-Connecting-IP: $1' $EURL${4:-/}; done"; }
count() { grep -c "^$1\$" || true; }
# IP의 요청 n개를 /slow로 보내 처리 중인 채로 붙잡는다 (가짜 api가 25초쯤 걸려서 응답한다)
HOLD_COUNT=0
hold() {
    for _ in $(seq 1 "$2"); do ec -s -m 40 -o /dev/null -H "CF-Connecting-IP: $1" "$EURL/slow" & HOLD_PIDS="$HOLD_PIDS $!"; HOLD_COUNT=$((HOLD_COUNT + 1)); done
    # 붙잡는 연결이 모두 nginx에 닿은 뒤에 돌아온다. docker exec는 시작이 느려서 기다리지 않으면 뒤따르는 요청과 겹치고,
    # 그러면 붙잡으려던 요청이 먼저 한도에 걸려 거절돼 한도를 채우지 못한다.
    for _ in $(seq 1 40); do
        [ "$($DC exec -T edge-client sh -c 'netstat -tn 2>/dev/null | grep -c ESTABLISHED')" -ge "$HOLD_COUNT" ] && break
        sleep 0.25
    done
    sleep 0.3
}
# 호스트의 docker exec를 죽여도 컨테이너 안의 curl은 남으므로 컨테이너 안에서도 끝낸다.
release() { [ -n "$HOLD_PIDS" ] && { kill $HOLD_PIDS 2>/dev/null; $DC exec -T edge-client pkill -x curl >/dev/null 2>&1; }; wait 2>/dev/null; HOLD_PIDS=""; HOLD_COUNT=0; }
# 응답 헤더 파일($1)과 본문 파일($2)이 problem+json이고 status($3)와 code($4)가 기대와 같은지 본다
is_problem() { header "$1" content-type | grep -q '^application/problem+json' && python3 -c "import json; d=json.load(open('$2')); assert d['status']==$3 and d['code']=='$4'" 2>/dev/null; }
# 상태 코드가 $4가 될 때까지 최대 5초 기다린다. 붙잡은 요청이 자리 잡는 시간을 주려는 것이다
wait_for_status() { local code=000; for _ in $(seq 1 10); do code=$(req "$1" "$2" "$3"); [ "$code" = "$4" ] && break; sleep 0.5; done; echo "$code"; }

echo "[0] 기동"
$DC up -d nginx api edge-client >/dev/null 2>&1 || fail "compose가 뜨지 않는다"
for _ in $(seq 1 30); do
    [ "$(curl -s -m 2 -o /dev/null -w '%{http_code}' "$URL/healthz")" = 200 ] && break
    sleep 1
done
# nginx는 시작할 때 api를 한 번 찾고 이후 10초마다 다시 찾으므로, 늦게 뜬 인스턴스까지 보일 때까지 기다린다.
discovered=0
start=$(date +%s)
for _ in $(seq 1 40); do
    if [ "$(stub_names 6 | grep -c .)" -eq 2 ]; then discovered=1; break; fi
    sleep 1
done
if [ "$discovered" -eq 1 ]; then pass "api 인스턴스 2개를 모두 찾았다 ($(( $(date +%s) - start ))초 걸림)"; else fail "40초 안에 api 인스턴스 2개를 찾지 못했다"; fi

echo "[1] 설정 문법과 기본"
if $DC exec -T nginx nginx -t >/dev/null 2>&1; then pass "nginx -t 통과"; else fail "nginx -t 실패"; fi
if [ "$(curl -s -m 3 -o /dev/null -w '%{http_code}' "$URL/healthz")" = 200 ]; then pass "/healthz 200"; else fail "/healthz가 200이 아니다"; fi
if curl -sI -m 3 "$URL/healthz" | tr -d '\r' | grep -qix 'server: nginx'; then pass "Server 헤더에 버전이 없다"; else fail "Server 헤더에 버전이 노출된다"; fi

echo "[2] 라운드로빈 (요청 20번)"
counts=$(stub_names 20)
kinds=$(echo "$counts" | grep -c .)
fewest=$(echo "$counts" | awk 'NR==1||$1<m{m=$1} END{print m+0}')
total=$(echo "$counts" | awk '{s+=$1} END{print s+0}')
if [ "$kinds" -eq 2 ] && [ "$fewest" -ge 8 ] && [ "$total" -eq 20 ]; then pass "두 인스턴스에 번갈아 분배 ($(echo "$counts" | tr -s ' \n' ' '))"; else fail "분배가 이상하다 (응답 ${total}/20): $(echo "$counts" | tr -s ' \n' ' ')"; fi

echo "[3] 요청 ID와 헤더 전달 (클라이언트가 보낸 값은 덮어써야 한다)"
hdr=$(mktemp)
resp=$(curl -s -m 10 -D "$hdr" -H "X-Request-ID: forged-by-client" -H "X-Forwarded-For: 6.6.6.6" "$URL/")
rid=$(header "$hdr" x-request-id)
stub_rid=$(echo "$resp" | sed -n 's/.*request_id=\([^ ]*\).*/\1/p')
if [[ "$rid" =~ ^[0-9a-f]{32}$ ]] && [ "$rid" = "$stub_rid" ]; then pass "응답 헤더와 api가 받은 X-Request-ID가 같고 nginx가 만든 값이다"; else fail "요청 ID 불일치 (헤더=$rid, api=$stub_rid)"; fi
line=$(log_line "$rid")
if [ -n "$line" ]; then pass "접근 로그에 같은 ID가 있다"; else fail "접근 로그에서 ${rid}를 못 찾음"; fi
if echo "$resp" | grep -q 'xff=[0-9a-f:.]' && ! echo "$resp" | grep -q 'xff=6.6.6.6'; then pass "위조된 X-Forwarded-For를 넘기지 않는다"; else fail "X-Forwarded-For가 없거나 위조값이 그대로 넘어간다: $resp"; fi
if echo "$resp" | grep -q 'xfp=http host=127.0.0.1:8088'; then pass "X-Forwarded-Proto와 Host 전달"; else fail "X-Forwarded-Proto 또는 Host가 다르다: $resp"; fi
rm -f "$hdr"

echo "[4] 실제 IP 복원 (Cloudflare 대역 안의 주소에서 온 요청)"
hdr=$(mktemp); out=$(mktemp)
tfull "$hdr" "$out" 203.0.113.7 GET / >/dev/null
resp=$(cat "$out")
rid=$(header "$hdr" x-request-id)
line=$(log_line "$rid")
if echo "$line" | grep -q 'ip=203.0.113.7 '; then pass "접근 로그에 CF-Connecting-IP 값이 남는다"; else fail "접근 로그에 복원된 IP가 없다: $line"; fi
if echo "$resp" | grep -q 'xff=203.0.113.7 '; then pass "api에는 복원된 IP가 X-Forwarded-For로 간다"; else fail "api가 받은 X-Forwarded-For가 다르다: $resp"; fi
if echo "$line" | grep -Eq 'rid=[0-9a-f]{32} .* 200 rt=[0-9.]+ urt=[0-9.]+'; then pass "접근 로그에 상태, 처리 시간, 업스트림 응답 시간이 있다"; else fail "접근 로그 형식이 다르다: $line"; fi
rm -f "$hdr" "$out"
# 운영 설정이 Cloudflare 대역만 믿는지는 파일을 목록과 정확히 비교해서도 확인한다(위 시험은 대역 안의 주소 하나만 본다).
# 대역을 갱신할 때는 nginx.conf와 이 목록을 같이 고친다. 출처: https://www.cloudflare.com/ips-v4/ , https://www.cloudflare.com/ips-v6/
expected_trust="173.245.48.0/20 103.21.244.0/22 103.22.200.0/22 103.31.4.0/22 141.101.64.0/18 108.162.192.0/18 190.93.240.0/20 188.114.96.0/20 197.234.240.0/22 198.41.128.0/17 162.158.0.0/15 104.16.0.0/13 104.24.0.0/14 172.64.0.0/13 131.0.72.0/22 2400:cb00::/32 2606:4700::/32 2803:f800::/32 2405:b500::/32 2405:8100::/32 2a06:98c0::/29 2c0f:f248::/32"
actual_sorted=$(grep -E '^\s*set_real_ip_from' ops/nginx/nginx.conf 2>/dev/null | awk '{print $2}' | tr -d ';' | sort)
expected_sorted=$(printf '%s\n' $expected_trust | sort)
extra=$(comm -13 <(echo "$expected_sorted") <(echo "$actual_sorted") | tr '\n' ' ')
missing=$(comm -23 <(echo "$expected_sorted") <(echo "$actual_sorted") | tr '\n' ' ')
if [ -z "$actual_sorted" ]; then
    fail "운영 nginx.conf에 set_real_ip_from이 없다"
elif [ -n "$extra" ] || [ -n "$missing" ]; then
    fail "운영 nginx.conf의 신뢰 대역이 Cloudflare 목록과 다르다 (추가: ${extra:-없음}/ 누락: ${missing:-없음})"
else
    pass "운영 nginx.conf는 Cloudflare 대역 $(echo "$actual_sorted" | grep -c .)개만 정확히 신뢰한다"
fi

id_list=$($DC ps -q api 2>/dev/null)
id1=$(echo "$id_list" | sed -n 1p)
id2=$(echo "$id_list" | sed -n 2p)
if [ -z "$id1" ] || [ -z "$id2" ]; then fail "api 인스턴스가 2개가 아니다"; fi

echo "[4c] 믿지 않는 경로는 CF-Connecting-IP를 무시한다 (헤더 위조)"
forged=198.51.100.66
# 게시된 포트(127.0.0.1:8088)로 들어온 요청: 운영자가 SSH 터널로 들어오는 경로다.
hdr=$(mktemp)
curl -s -m 10 -D "$hdr" -o /dev/null -H "CF-Connecting-IP: $forged" "$URL/"
rid=$(header "$hdr" x-request-id)
line=""; [ -n "$rid" ] && line=$(log_line "$rid")
if [ -n "$line" ] && ! echo "$line" | grep -q "ip=$forged "; then pass "게시된 포트로 온 위조 헤더는 무시된다 ($(echo "$line" | grep -o 'ip=[^ ]*'))"; else fail "게시된 포트로 온 위조 헤더가 방문자 IP가 됐거나 로그를 못 찾았다: ${line:-없음}"; fi
# 같은 compose 네트워크(default)의 다른 컨테이너: Cloudflare 대역이 아니다.
rid=$(docker exec "$id1" wget -S -O /dev/null --header "CF-Connecting-IP: $forged" http://nginx/ 2>&1 | tr -d '\r' | awk 'tolower($1)=="x-request-id:"{print $2}')
line=""; [ -n "$rid" ] && line=$(log_line "$rid")
if [ -n "$line" ] && ! echo "$line" | grep -q "ip=$forged "; then pass "같은 compose 네트워크의 다른 컨테이너가 보낸 위조 헤더는 무시된다 ($(echo "$line" | grep -o 'ip=[^ ]*'))"; else fail "다른 컨테이너가 보낸 위조 헤더가 방문자 IP가 됐거나 로그를 못 찾았다: ${line:-없음}"; fi
rm -f "$hdr"

echo "[5] 응답이 멈춘 api (연결은 받지만 응답을 안 줄 때)"
# pause하면 프로세스가 얼어서 연결은 커널이 받아 주지만 응답은 오지 않는다. 연결 시간 초과가 아니라 읽기 시간 초과가 걸리는 경우다.
docker pause "$id1" >/dev/null 2>&1
ok=0
slowest=0
for _ in $(seq 1 8); do
    r=$(curl -s -m 12 -o /dev/null -w '%{http_code} %{time_total}' "$URL/")
    [ "${r%% *}" = 200 ] && ok=$((ok + 1))
    slowest=$(echo "${r##* } $slowest" | awk '{print ($1 > $2) ? $1 : $2}')
done
docker unpause "$id1" >/dev/null 2>&1
if [ "$ok" -eq 8 ] && [ "$(echo "$slowest" | awk '{print ($1 < 9) ? 1 : 0}')" -eq 1 ]; then pass "멈춘 인스턴스가 있어도 8번 모두 200 (가장 느린 응답 ${slowest}초)"; else fail "성공 $ok/8, 가장 느린 응답 ${slowest}초"; fi
# 다음 시험이 영향받지 않게 멈췄던 인스턴스가 다시 분배 대상이 될 때까지 기다린다.
for _ in $(seq 1 40); do [ "$(stub_names 6 | grep -c .)" -eq 2 ] && break; sleep 1; done

echo "[6] 한쪽 api가 죽었을 때"
docker stop "$id1" >/dev/null 2>&1
ok=0
for _ in $(seq 1 12); do [ "$(http_status)" = 200 ] && ok=$((ok + 1)); done
kinds=$(stub_names 6 | grep -c .)
if [ "$ok" -eq 12 ] && [ "$kinds" -eq 1 ]; then pass "한쪽이 죽어도 12번 모두 200, 남은 인스턴스가 처리"; else fail "성공 $ok/12, 응답한 인스턴스 ${kinds}개"; fi

echo "[7] 둘 다 죽었을 때"
docker stop "$id2" >/dev/null 2>&1
hdr=$(mktemp); out=$(mktemp)
code=$(curl -s -m 20 -D "$hdr" -o "$out" -w '%{http_code}' "$URL/")
case "$code" in 502|503|504) pass "오류 상태 코드 $code" ;; *) fail "오류 상태 코드가 502/503/504가 아니다: $code" ;; esac
if header "$hdr" content-type | grep -q '^application/problem+json'; then pass "Content-Type: application/problem+json"; else fail "Content-Type이 problem+json이 아니다"; fi
if python3 -c "import json; d=json.load(open('$out')); assert d['status']==$code and d['code']" 2>/dev/null; then pass "본문이 JSON이고 status와 code가 있다"; else fail "본문 형식이 틀리다: $(cat "$out")"; fi
if [[ "$(header "$hdr" x-request-id)" =~ ^[0-9a-f]{32}$ ]]; then pass "오류 응답에도 X-Request-ID가 있다"; else fail "오류 응답에 X-Request-ID가 없다"; fi
if [ "$(curl -s -m 3 -o /dev/null -w '%{http_code}' "$URL/healthz")" = 200 ]; then pass "api가 없어도 /healthz는 200"; else fail "api가 없을 때 /healthz가 200이 아니다"; fi
rm -f "$hdr" "$out"

echo "[8] 복구 (다시 뜬 api를 자동으로 찾는지)"
docker start "$id1" "$id2" >/dev/null 2>&1
recovered=0
for _ in $(seq 1 60); do
    if [ "$(stub_names 6 | grep -c .)" -eq 2 ]; then recovered=1; break; fi
    sleep 1
done
if [ "$recovered" -eq 1 ]; then pass "둘 다 복구되어 다시 분배된다"; else fail "60초 안에 복구되지 않았다"; fi

echo "[9] 쓰기 요청 속도 제한 (IP당 초당 ${LIMIT_WRITE_RATE}건, burst ${LIMIT_WRITE_BURST})"
ip=203.0.113.10
codes=$(burst "$ip" POST 12)
ok=$(echo "$codes" | count 200); limited=$(echo "$codes" | count 429)
# burst 5에 처음 한 건이 더해져 6건이 통과하고, 그 사이 토큰이 최대 한 개 차오른다
if [ "$ok" -ge 5 ] && [ "$ok" -le 8 ] && [ $((ok + limited)) -eq 12 ]; then pass "POST 12번 중 ${ok}번 통과, ${limited}번 429"; else fail "POST 12번의 결과가 이상하다: $(echo "$codes" | sort | uniq -c | tr -s ' \n' ' ')"; fi
hdr=$(mktemp); out=$(mktemp); code=000
for _ in $(seq 1 10); do
    code=$(tfull "$hdr" "$out" "$ip" POST /)
    [ "$code" = 429 ] && break
done
if [ "$code" != 429 ]; then
    fail "한도를 넘긴 POST가 429를 받지 못했다 (마지막 $code)"
else
    if [[ "$(header "$hdr" retry-after)" =~ ^[0-9]+$ ]]; then pass "429에 Retry-After(초)가 있다"; else fail "Retry-After가 없거나 숫자가 아니다: '$(header "$hdr" retry-after)'"; fi
    if is_problem "$hdr" "$out" 429 TOO_MANY_REQUESTS; then pass "429 본문이 problem+json이고 code=TOO_MANY_REQUESTS"; else fail "429 본문 형식이 틀리다: $(cat "$out")"; fi
    if [[ "$(header "$hdr" x-request-id)" =~ ^[0-9a-f]{32}$ ]]; then pass "429 응답에도 X-Request-ID가 있다"; else fail "429 응답에 X-Request-ID가 없다"; fi
fi
rm -f "$hdr" "$out"
if [ -z "$(curl -sI -m 3 "$URL/healthz" | tr -d '\r' | grep -i '^retry-after')" ]; then pass "정상 응답에는 Retry-After가 없다"; else fail "정상 응답에 Retry-After가 붙는다"; fi
if [ "$(req 203.0.113.11 POST /)" = 200 ]; then pass "다른 IP는 영향받지 않는다"; else fail "한도를 넘긴 IP 때문에 다른 IP도 막혔다"; fi
if [ "$(burst "$ip" GET 30 / | count 200)" -eq 30 ]; then pass "쓰기 한도를 넘긴 IP도 읽기 요청 30번은 모두 200"; else fail "쓰기 한도 때문에 읽기 요청이 제한됐다"; fi
if [ "$(burst "$ip" GET 30 /healthz | count 200)" -eq 30 ]; then pass "한도를 넘긴 IP도 /healthz 30번은 모두 200"; else fail "/healthz가 제한됐다"; fi
n=0
for method in PUT DELETE PATCH; do
    n=$((n + 1))
    limited=$(burst "203.0.113.2$n" "$method" 12 | count 429)
    if [ "$limited" -ge 3 ]; then pass "${method}도 제한된다 (12번 중 ${limited}번 429)"; else fail "${method}가 제한되지 않는다 (429 ${limited}번)"; fi
done
sleep 3
if [ "$(req "$ip" POST /)" = 200 ]; then pass "3초 뒤 같은 IP의 쓰기가 다시 통과한다"; else fail "3초가 지나도 쓰기가 계속 막힌다"; fi

echo "[9b] 읽기 요청 속도 제한 (IP당 초당 ${LIMIT_READ_RATE}건, burst ${LIMIT_READ_BURST})"
ip=203.0.113.30
codes=$(burst "$ip" GET 150 /)
ok=$(echo "$codes" | count 200); limited=$(echo "$codes" | count 429)
if [ "$ok" -ge 41 ] && [ "$limited" -ge 20 ] && [ $((ok + limited)) -eq 150 ]; then pass "GET 150번 중 ${ok}번 통과, ${limited}번 429"; else fail "GET 150번의 결과가 이상하다: $(echo "$codes" | sort | uniq -c | tr -s ' \n' ' ')"; fi
# 캐시가 주는 응답도 세야 한다. 세지 않으면 한 IP가 연결과 대역폭을 끝없이 쓸 수 있다.
if [ "$(burst "$ip" GET 60 /api/v1/stations | count 429)" -ge 10 ]; then pass "캐시되는 경로의 읽기도 제한된다"; else fail "캐시되는 경로의 읽기가 제한되지 않는다"; fi
if [ "$(req 203.0.113.31 GET /)" = 200 ]; then pass "다른 IP의 읽기는 영향받지 않는다"; else fail "한 IP의 읽기 때문에 다른 IP도 막혔다"; fi
if [ "$(burst "$ip" GET 60 /healthz | count 200)" -eq 60 ]; then pass "읽기 한도를 넘긴 IP도 /healthz는 200"; else fail "/healthz가 읽기 제한에 걸린다"; fi

echo "[10] 동시 연결 제한 (IP당 ${LIMIT_CONN_PER_IP}개, 서버 전체 ${LIMIT_CONN_TOTAL}개)"
hold 203.0.113.40 3
if [ "$(wait_for_status 203.0.113.40 GET / 503)" = 503 ]; then pass "IP당 한도(${LIMIT_CONN_PER_IP})를 채운 IP의 다음 요청은 503"; else fail "처리 중 요청이 한도만큼 쌓여도 503이 나지 않는다"; fi
hdr=$(mktemp); out=$(mktemp)
tfull "$hdr" "$out" 203.0.113.40 GET / >/dev/null
if is_problem "$hdr" "$out" 503 SERVICE_UNAVAILABLE; then pass "503 본문이 problem+json이고 code=SERVICE_UNAVAILABLE"; else fail "503 본문 형식이 틀리다: $(cat "$out")"; fi
rm -f "$hdr" "$out"
if [ "$(req 203.0.113.41 GET /)" = 200 ]; then pass "다른 IP는 영향받지 않는다"; else fail "한 IP의 연결 때문에 다른 IP도 막혔다"; fi
if [ "$(req 203.0.113.40 GET /healthz)" = 200 ]; then pass "한도를 채운 IP도 /healthz는 200"; else fail "/healthz가 동시 연결 제한에 걸린다"; fi
release
if [ "$(wait_for_status 203.0.113.40 GET / 200)" = 200 ]; then pass "붙잡던 요청이 끝나면 다시 통과한다"; else fail "연결을 닫았는데도 계속 막힌다"; fi
# 각 IP는 IP당 한도(3) 이하인데 합계가 전체 한도(5)에 닿는 경우다. 새 IP의 요청이 막히면 전체 한도가 작동한 것이다
hold 203.0.113.50 2; hold 203.0.113.51 2; hold 203.0.113.52 1
if [ "$(wait_for_status 203.0.113.53 GET / 503)" = 503 ]; then pass "전체 한도(${LIMIT_CONN_TOTAL})가 차면 연결이 하나도 없는 새 IP도 503"; else fail "전체 동시 연결 한도가 작동하지 않는다"; fi
release
if [ "$(wait_for_status 203.0.113.53 GET / 200)" = 200 ]; then pass "연결이 풀리면 새 IP도 통과한다"; else fail "연결을 닫았는데 전체 한도가 풀리지 않는다"; fi

echo "[11] 한도 설정 (환경변수)"
# 셸 값이 .env보다 우선하므로 빈 값으로 덮어써서 .env에 한도가 있어도 compose의 기본값(${VAR:-5})이 고르게 한다. env -u로 지우면 .env 값을 읽는다.
defaults=$(LIMIT_WRITE_RATE= LIMIT_WRITE_BURST= LIMIT_READ_RATE= LIMIT_READ_BURST= LIMIT_CONN_PER_IP= LIMIT_CONN_TOTAL= $DC config 2>/dev/null)
for pair in LIMIT_WRITE_RATE=5 LIMIT_WRITE_BURST=20 LIMIT_READ_RATE=20 LIMIT_READ_BURST=40 LIMIT_CONN_PER_IP=30 LIMIT_CONN_TOTAL=400; do
    if echo "$defaults" | grep -Eq "^ +${pair%%=*}: \"?${pair#*=}\"?\$"; then pass "환경변수가 없으면 ${pair%%=*}는 ${pair#*=}"; else fail "${pair%%=*}의 기본값이 기대(${pair#*=})와 다르다"; fi
done
# 값이 틀렸을 때 한도 없이 조용히 뜨면 과부하 방어가 꺼진 줄 모르고 운영한다
# 종료 코드만 보면 컨테이너가 뜨지 못한 것도 통과가 되므로 nginx가 값을 거절한 문구를 확인한다
out=$($DC run --rm -T -e LIMIT_WRITE_RATE=abc nginx nginx -t 2>&1)
if echo "$out" | grep -q 'invalid rate'; then pass "잘못된 값이면 nginx 설정 검사가 실패한다"; else fail "잘못된 값(abc)을 nginx가 거절하지 않았다: $(echo "$out" | tail -1)"; fi

echo "[12] TLS (nginx 443, 시험용 인증서)"
# openssl s_client로 협상 결과를 읽는다. 실패하면 "(NONE) (NONE)"이 나오고 응답이 아예 없으면 빈 값이다.
negotiated() { echo | openssl s_client -connect "127.0.0.1:$SPORT" -servername "$SNAME" "$@" 2> /dev/null | sed -n 's/^New, \([^,]*\), Cipher is \(.*\)$/\1 \2/p' | head -1; }
tls_curl() { curl -s -m 10 --resolve "$SNAME:$SPORT:127.0.0.1" --cacert "$CERT_DIR/fullchain.pem" "$@"; }
fingerprint_file() { openssl x509 -in "$1" -noout -fingerprint -sha256 2> /dev/null | cut -d= -f2; }
fingerprint_served() { echo | openssl s_client -connect "127.0.0.1:$SPORT" -servername "$SNAME" 2> /dev/null | openssl x509 -noout -fingerprint -sha256 2> /dev/null | cut -d= -f2; }
# nginx가 실제로 읽는 설정(conf.d 포함)에서 지시어의 값을 모은다
directive() { $DC exec -T nginx nginx -T 2> /dev/null | awk -v d="$1" '$1==d {$1=""; gsub(/;/, ""); sub(/^ /, ""); print}' | sort -u; }

p12=$(negotiated -tls1_2); p13=$(negotiated -tls1_3)
if [[ "$p12" == TLSv1.2* ]]; then pass "TLS 1.2로 접속된다 ($p12)"; else fail "TLS 1.2로 접속되지 않는다: ${p12:-응답 없음}"; fi
if [[ "$p13" == TLSv1.3* ]]; then pass "TLS 1.3으로 접속된다 ($p13)"; else fail "TLS 1.3으로 접속되지 않는다: ${p13:-응답 없음}"; fi
# TLS 1.1을 거절하는지는 같은 클라이언트가 1.2로는 접속된다는 것(위 결과)과 함께 봐야 한다. 클라이언트가 못 해서 실패한 것과 구별하려는 것이다.
if ! openssl s_client -help 2>&1 | grep -q -- '-tls1_1'; then
    fail "호스트 openssl이 -tls1_1을 지원하지 않아 TLS 1.1 거절을 시험할 수 없다"
else
    p11=$(negotiated -tls1_1 -cipher 'DEFAULT:@SECLEVEL=0')
    if [[ "$p12" == TLSv1.2* ]] && { [ -z "$p11" ] || [[ "$p11" == "(NONE)"* ]]; }; then pass "TLS 1.1은 거절하고 TLS 1.2는 받는다"; else fail "TLS 1.1 거절을 확인하지 못했다 (1.2: ${p12:-없음}, 1.1: ${p11:-응답 없음})"; fi
fi
protocols=$(directive ssl_protocols)
if [ "$protocols" = "TLSv1.2 TLSv1.3" ]; then pass "설정의 ssl_protocols는 TLSv1.2 TLSv1.3 하나뿐이다"; else fail "설정의 ssl_protocols가 다르다: ${protocols:-없음}"; fi
# Mozilla 서버 설정 가이드 6.0의 intermediate: TLS 1.2 이상, 암호군은 ECDHE 6개(DHE는 목록에서 빠졌다)
strong=$(negotiated -tls1_2 -cipher ECDHE-RSA-AES128-GCM-SHA256); weak=$(negotiated -tls1_2 -cipher 'AES128-SHA:@SECLEVEL=0')
if [[ "$strong" == TLSv1.2* ]] && { [ -z "$weak" ] || [[ "$weak" == "(NONE)"* ]]; }; then pass "ECDHE-GCM 암호군은 받고 약한 암호군(AES128-SHA)은 거절한다"; else fail "암호군 정책이 다르다 (강: ${strong:-없음}, 약: ${weak:-응답 없음})"; fi
ciphers=$(directive ssl_ciphers)
expected_ciphers="ECDHE-ECDSA-AES128-GCM-SHA256:ECDHE-RSA-AES128-GCM-SHA256:ECDHE-ECDSA-AES256-GCM-SHA384:ECDHE-RSA-AES256-GCM-SHA384:ECDHE-ECDSA-CHACHA20-POLY1305:ECDHE-RSA-CHACHA20-POLY1305"
if [ "$ciphers" = "$expected_ciphers" ]; then pass "설정의 ssl_ciphers는 Mozilla intermediate(가이드 6.0)와 같다"; else fail "설정의 ssl_ciphers가 다르다: ${ciphers:-없음}"; fi
# 암호군은 접속하는 쪽이 고른다(ssl_prefer_server_ciphers off). 서버 목록에서는 AES128이 AES256보다 앞이라, 서버 우선이 켜져 있으면 접속하는 쪽이 AES256을 먼저 불러도 AES128이 선택된다.
pref=$(negotiated -tls1_2 -cipher 'ECDHE-RSA-AES256-GCM-SHA384:ECDHE-RSA-AES128-GCM-SHA256')
if [ "$pref" = "TLSv1.2 ECDHE-RSA-AES256-GCM-SHA384" ]; then pass "접속하는 쪽이 먼저 부른 암호군이 선택된다 (서버 우선 꺼짐)"; else fail "접속하는 쪽의 우선순위가 지켜지지 않는다: ${pref:-응답 없음}"; fi
# 세션 티켓은 발급하지 않는다(ssl_session_tickets off). 접속이 됐는지($p12)를 함께 봐서 연결 실패를 "티켓 없음"으로 착각하지 않는다.
tickets=$(echo | openssl s_client -connect "127.0.0.1:$SPORT" -servername "$SNAME" -tls1_2 2> /dev/null | grep -c 'TLS session ticket' || true)
if [[ "$p12" == TLSv1.2* ]] && [ "$tickets" = 0 ]; then pass "세션 티켓을 발급하지 않는다"; else fail "세션 티켓이 발급되거나 접속이 안 된다 (티켓 표시 ${tickets}줄, 접속: ${p12:-없음})"; fi
# 티켓이 없어도 서버의 세션 캐시로 재접속이 이어진다(ssl_session_cache). -reconnect는 같은 세션으로 5번 다시 접속한다. TLS 1.2만 시험한다.
reused=$(echo | openssl s_client -connect "127.0.0.1:$SPORT" -servername "$SNAME" -tls1_2 -reconnect 2> /dev/null | grep -c '^Reused, TLSv1.2' || true)
if [ "$reused" = 5 ]; then pass "세션 캐시로 TLS 1.2 재접속 5번이 모두 이어진다"; else fail "세션 재접속이 이어지지 않는다 (${reused}/5)"; fi
# 유지 시간은 기다려서 확인할 수 없으므로 설정 값만 본다.
sess_timeout=$(directive ssl_session_timeout)
if [ "$sess_timeout" = "1d" ]; then pass "설정의 ssl_session_timeout은 1d다"; else fail "설정의 ssl_session_timeout이 다르다: ${sess_timeout:-없음}"; fi
code=$(tls_curl -o /dev/null -w '%{http_code}' "https://$SNAME:$SPORT/healthz")
body=$(tls_curl "https://$SNAME:$SPORT/")
if [ "$code" = 200 ]; then pass "HTTPS로 /healthz가 200이다 (인증서 이름 검증까지 통과)"; else fail "HTTPS /healthz가 200이 아니다: ${code:-연결 실패}"; fi
if echo "$body" | grep -q 'xfp=https'; then pass "HTTPS로 온 요청은 api에 X-Forwarded-Proto=https로 전달된다"; else fail "HTTPS 요청이 api에 https로 전달되지 않았다: ${body:-응답 없음}"; fi
served=$(fingerprint_served)
if [ -n "$served" ] && [ "$served" = "$(fingerprint_file "$CERT_DIR/fullchain.pem")" ]; then pass "nginx가 내주는 인증서는 마운트한 시험용 인증서다"; else fail "nginx가 내주는 인증서가 마운트한 인증서와 다르다 (내준 것: ${served:-없음})"; fi
resp=$(ec -s -m 10 --cacert /certs/fullchain.pem -H "CF-Connecting-IP: 203.0.113.77" "https://$SNAME/")
if echo "$resp" | grep -q 'xff=203.0.113.77 '; then pass "Cloudflare 대역에서 HTTPS로 온 요청도 방문자 IP가 복원된다"; else fail "HTTPS로 온 요청의 방문자 IP가 복원되지 않았다: ${resp:-응답 없음}"; fi

echo "[13] 인증서 교체 (갱신 뒤 nginx 재로드)"
old_fp=$(fingerprint_served)
newdir=$(mktemp -d); bash ops/nginx/test/make-test-cert.sh "$newdir" "$SNAME"
cp "$newdir/fullchain.pem" "$CERT_DIR/fullchain.pem"; cp "$newdir/privkey.pem" "$CERT_DIR/privkey.pem"
$DC exec -T nginx nginx -s reload > /dev/null 2>&1
sleep 1
new_fp=$(fingerprint_served)
if [ -n "$old_fp" ] && [ "$new_fp" = "$(fingerprint_file "$newdir/fullchain.pem")" ] && [ "$new_fp" != "$old_fp" ]; then pass "인증서 파일을 바꾸고 nginx를 재로드하면 새 인증서를 내준다"; else fail "재로드 뒤에도 새 인증서가 아니다 (이전: ${old_fp:-없음}, 이후: ${new_fp:-없음})"; fi
rm -rf "$newdir"

echo "[14] 인증서가 없거나 틀리면 설정 검사가 실패한다 (조용히 평문으로만 뜨지 않는다)"
keep=$(mktemp -d); cp "$CERT_DIR/fullchain.pem" "$CERT_DIR/privkey.pem" "$keep"/
other=$(mktemp -d); bash ops/nginx/test/make-test-cert.sh "$other" "$SNAME"
nginx_t() { $DC exec -T nginx nginx -t > /dev/null 2>&1; }
rm -f "$CERT_DIR/fullchain.pem" "$CERT_DIR/privkey.pem"
if nginx_t; then fail "인증서 파일이 없는데 nginx 설정 검사가 통과한다"; else pass "인증서 파일이 없으면 nginx 설정 검사가 실패한다"; fi
echo garbage > "$CERT_DIR/fullchain.pem"; echo garbage > "$CERT_DIR/privkey.pem"
if nginx_t; then fail "깨진 인증서인데 nginx 설정 검사가 통과한다"; else pass "깨진 인증서면 nginx 설정 검사가 실패한다"; fi
cp "$keep/fullchain.pem" "$CERT_DIR/fullchain.pem"; cp "$other/privkey.pem" "$CERT_DIR/privkey.pem"
if nginx_t; then fail "인증서와 키가 서로 맞지 않는데 nginx 설정 검사가 통과한다"; else pass "인증서와 키가 서로 맞지 않으면 nginx 설정 검사가 실패한다"; fi
cp "$keep/fullchain.pem" "$keep/privkey.pem" "$CERT_DIR"/
if nginx_t; then pass "원래 인증서로 되돌리면 설정 검사가 통과한다"; else fail "원래 인증서로 되돌렸는데 설정 검사가 실패한다"; fi
rm -rf "$keep" "$other"

echo "[15] /actuator는 공개 포트로 나가지 않는다 (깊이 있는 방어)"
bad=""
for path in /actuator /actuator/ /actuator/health /actuator/prometheus /actuator/health/liveness //actuator/health /%61ctuator/health; do
    c=$(ec -s -m 10 -o /dev/null -w '%{http_code}' "$EURL$path")
    [ "$c" = 404 ] || bad="$bad ${path}(${c})"
done
if [ -z "$bad" ]; then pass "/actuator 계열 경로 7개가 모두 404다 (이중 슬래시와 %61 우회 포함)"; else fail "404가 아닌 경로:$bad"; fi
hdr=$(mktemp); out=$(mktemp)
tfull "$hdr" "$out" 203.0.113.80 GET /actuator/prometheus > /dev/null
if is_problem "$hdr" "$out" 404 NOT_FOUND; then pass "/actuator의 404 본문이 problem+json이고 code=NOT_FOUND다"; else fail "/actuator의 404 본문 형식이 틀리다: $(cat "$out")"; fi
rm -f "$hdr" "$out"
if [ "$(ec -s -m 10 -o /dev/null -w '%{http_code}' "$EURL/healthz")" = 200 ]; then pass "막은 뒤에도 /healthz는 200이다"; else fail "/healthz가 200이 아니다"; fi
if ec -s -m 10 "$EURL/actuator-like-path" | grep -q 'stub='; then pass "다른 경로는 지금처럼 api로 전달된다"; else fail "다른 경로가 api로 전달되지 않는다"; fi

echo "[16] 인증서 파일이 바뀌면 nginx가 스스로 재로드한다 (확인 주기 1초)"
# 워커 프로세스 번호 목록. 재로드되면 새 워커가 떠서 번호가 바뀐다.
# 재로드 직후 잠깐 남아 있는 "종료 중인" 옛 워커는 세지 않는다.
workers() { $DC exec -T nginx sh -c "ps -o pid,args | grep 'nginx: worker process' | grep -v 'grep\|shutting down' | awk '{print \$1}' | sort | tr '\n' ' '"; }
emerg_count() { $DC logs nginx 2>&1 | grep -c 'emerg' || true; }
# 기대한 인증서가 내려올 때까지 최대 20초 기다린다.
wait_served() { for _ in $(seq 1 40); do [ "$(fingerprint_served)" = "$1" ] && return 0; sleep 0.5; done; return 1; }

before=$(workers)
sleep 4
if [ -n "$before" ] && [ "$(workers)" = "$before" ]; then pass "인증서가 그대로면 재로드하지 않는다 (워커 프로세스가 같다)"; else fail "인증서가 그대로인데 워커가 바뀌었거나 워커를 못 읽었다: '$before' -> '$(workers)'"; fi

swap=$(mktemp -d); bash ops/nginx/test/make-test-cert.sh "$swap" "$SNAME"
cp "$swap/fullchain.pem" "$CERT_DIR/fullchain.pem"; cp "$swap/privkey.pem" "$CERT_DIR/privkey.pem"
if wait_served "$(fingerprint_file "$swap/fullchain.pem")"; then pass "파일만 바꾸면 사람이 재로드하지 않아도 새 인증서를 내준다"; else fail "20초가 지나도 새 인증서를 내주지 않는다 (내주는 것: $(fingerprint_served))"; fi
after=$(workers)
if [ -n "$after" ] && [ "$after" != "$before" ]; then pass "재로드로 워커 프로세스가 새로 떴다"; else fail "워커가 그대로다: '$before' -> '$after'"; fi
# 재로드를 마친 뒤에는 파일이 그대로이므로 다시 재로드하지 않는다(재로드한 내용을 기억하지 못하면 매번 재로드한다).
sleep 3
settled=$(workers)
sleep 3
if [ -n "$settled" ] && [ "$(workers)" = "$settled" ]; then pass "재로드한 뒤에는 파일이 그대로인 동안 다시 재로드하지 않는다"; else fail "재로드한 뒤에도 워커가 계속 바뀐다: '$settled' -> '$(workers)'"; fi

# 인증서와 키가 서로 안 맞는 중간 상태(갱신 도중이나 실수)에서는 반영하지 않고 기존 인증서로 계속 응답한다.
good_fp=$(fingerprint_served)
broken=$(mktemp -d); bash ops/nginx/test/make-test-cert.sh "$broken" "$SNAME"
emerg_before=$(emerg_count)
cp "$broken/fullchain.pem" "$CERT_DIR/fullchain.pem"
sleep 4
status=$(curl -s -k -m 10 --resolve "$SNAME:$SPORT:127.0.0.1" -o /dev/null -w '%{http_code}' "https://$SNAME:$SPORT/healthz")
if [ "$(fingerprint_served)" = "$good_fp" ] && [ "$status" = 200 ]; then pass "짝이 안 맞는 파일은 반영하지 않고 기존 인증서로 계속 응답한다"; else fail "짝이 안 맞는 상태에서 응답이 달라졌다 (HTTPS $status, 지문 변경: $([ "$(fingerprint_served)" = "$good_fp" ] && echo 없음 || echo 있음))"; fi
# 맞지 않는 쌍은 nginx에 재로드를 시키기 전에 설정 검사에서 걸러야 한다. 걸러지지 않으면 nginx가 재로드를 시도하다 오류 로그를 남긴다.
if [ "$(emerg_count)" = "$emerg_before" ]; then pass "짝이 안 맞는 동안 nginx 오류 로그에 새 오류가 쌓이지 않는다"; else fail "짝이 안 맞는 동안 nginx 오류 로그가 늘었다 ($emerg_before -> $(emerg_count))"; fi
cp "$broken/privkey.pem" "$CERT_DIR/privkey.pem"
if wait_served "$(fingerprint_file "$broken/fullchain.pem")"; then pass "짝을 맞추면 다시 반영한다"; else fail "짝을 맞춘 뒤에도 새 인증서를 내주지 않는다"; fi
rm -rf "$swap" "$broken"

echo "[17] blackbox_exporter가 nginx가 내주는 인증서의 만료일을 읽는다"
$DC up -d blackbox > /dev/null 2>&1 || fail "blackbox가 뜨지 않는다"
sleep 2
probe() { $DC exec -T nginx wget -q -O - "http://blackbox:9115/probe?module=tls_expiry&target=$1" 2> /dev/null; }
metric() { echo "$1" | awk -v name="$2" '$1==name {print $2}'; }
not_after() {
    python3 - "$1" << 'PY'
import ssl, subprocess, sys
end = subprocess.run(["openssl", "x509", "-noout", "-enddate", "-in", sys.argv[1]], capture_output=True, text=True).stdout.strip().split("=", 1)[1]
print(int(ssl.cert_time_to_seconds(end)))
PY
}
out=$(probe "https://nginx:443/healthz")
want=$(not_after "$CERT_DIR/fullchain.pem")
seen=$(metric "$out" probe_ssl_earliest_cert_expiry)
if [ "$(metric "$out" probe_success)" = 1 ]; then pass "자체 서명 인증서를 내주는 nginx에도 probe가 성공한다"; else fail "probe가 성공하지 않았다: ${out:-응답 없음}"; fi
if [ -n "$seen" ] && [ "$(python3 -c "print(int(float('$seen')))")" = "$want" ]; then pass "읽은 만료일이 nginx가 내주는 인증서의 만료일과 같다 ($want)"; else fail "만료일이 다르다 (읽은 값: ${seen:-없음}, 기대: $want)"; fi
http_out=$(probe "http://nginx:80/healthz")
if [ "$(metric "$http_out" probe_success)" = 0 ]; then pass "HTTPS가 아니면 probe가 실패한다"; else fail "HTTP 주소인데 probe가 실패로 나오지 않았다: ${http_out:-응답 없음}"; fi

echo "[18] Authenticated Origin Pulls (클라이언트 인증서 확인, #39)"
# 시험 서버 인증서를 믿고 시험용 도메인으로 접속한다. 클라이언트 인증서를 내미는 세 가지 방식: 없음, 시험 nginx가 믿는 CA가 서명한 것, 다른 CA가 서명한 것.
HTTPS_URL="https://$SNAME:$SPORT"
aop_curl() { curl -s -m 10 --resolve "$SNAME:$SPORT:127.0.0.1" --cacert "$CERT_DIR/fullchain.pem" "$@"; }
no_cert() { aop_curl "$@"; }
our_cert() { aop_curl --cert "$AOP_DIR/client.pem" --key "$AOP_DIR/client.key" "$@"; }
other_cert() { aop_curl --cert "$OTHER_DIR/client.pem" --key "$OTHER_DIR/client.key" "$@"; }
# 사용: aop_status no_cert|our_cert|other_cert [경로]
aop_status() { "$1" -o /dev/null -w '%{http_code}' "$HTTPS_URL${2:-/healthz}"; }
# 요청 한 번의 접근 로그 줄을 낸다. /healthz는 로그를 끄므로 api로 가는 /로 보내고, 응답의 요청 ID로 줄을 찾는다.
aop_log() {
    local rid; rid=$("$1" -D - -o /dev/null "$HTTPS_URL/" | tr -d '\r' | awk -F': ' 'tolower($1)=="x-request-id"{print $2}')
    if [ -z "$rid" ]; then echo "(응답에 요청 ID가 없다)"; return; fi
    log_line "$rid"
}
# nginx를 주어진 모드로 새로 만들고 응답할 때까지 기다린다(설정 템플릿은 컨테이너가 시작할 때 채워진다). 모드를 비우면 compose의 기본값이 적용된다.
set_mode() {
    if [ -n "$1" ]; then AOP_VERIFY=$1 $DC up -d --force-recreate --no-deps nginx > /dev/null 2>&1
    # 빈 값은 .env의 AOP_VERIFY보다 우선하고 compose의 ${AOP_VERIFY:-optional}에서는 값이 없는 것으로 보여 기본값이 쓰인다. env -u로 지우면 compose가 .env를 읽는다.
    else AOP_VERIFY= $DC up -d --force-recreate --no-deps nginx > /dev/null 2>&1; fi
    for _ in $(seq 1 30); do
        [ "$(curl -s -m 2 -o /dev/null -w '%{http_code}' "$URL/healthz")" = 200 ] && return 0
        sleep 1
    done
    return 1
}

set_mode "" || fail "기본 설정으로 nginx가 뜨지 않는다"
mode=$(directive ssl_verify_client); ca_in_conf=$(directive ssl_client_certificate)
if [ "$mode" = on ]; then pass "기본 모드는 on이다 (인증서가 없거나 믿는 CA의 것이 아니면 거절한다)"; else fail "기본 모드가 on이 아니다: ${mode:-없음}"; fi
if [ "$(aop_status no_cert)" = 400 ] && [ "$(aop_status our_cert)" = 200 ]; then pass "기본 모드에서 인증서가 없으면 400이고 믿는 CA의 인증서로는 200이다"; else fail "기본 모드의 동작이 다르다 (인증서 없음 $(aop_status no_cert), 믿는 CA $(aop_status our_cert))"; fi
if [ "$ca_in_conf" = /etc/nginx/origin-pull-ca.pem ]; then pass "클라이언트 인증서를 확인하는 CA는 /etc/nginx/origin-pull-ca.pem이다"; else fail "CA 경로가 다르다: ${ca_in_conf:-없음}"; fi

set_mode optional || fail "optional로 nginx가 뜨지 않는다"
if [ "$(aop_status no_cert)" = 200 ]; then pass "optional: 인증서가 없어도 200이다"; else fail "optional: 인증서가 없을 때 200이 아니다: $(aop_status no_cert)"; fi
if [ "$(aop_status our_cert)" = 200 ]; then pass "optional: 믿는 CA가 서명한 인증서로도 200이다"; else fail "optional: 믿는 CA의 인증서로 200이 아니다: $(aop_status our_cert)"; fi
# optional은 "인증서가 없는 것"만 봐준다. 내밀었는데 믿는 CA의 것이 아니면 거절한다.
if [ "$(aop_status other_cert)" = 400 ]; then pass "optional: 다른 CA가 서명한 인증서는 400으로 거절한다"; else fail "optional: 다른 CA의 인증서가 거절되지 않았다: $(aop_status other_cert)"; fi
line=$(aop_log our_cert)
if echo "$line" | grep -Eq ' cvr=(9|10) cv=SUCCESS$'; then pass "로그에 인증 결과 SUCCESS와 인증서 남은 일수(9~10일)가 남는다"; else fail "믿는 CA의 인증서 요청 로그가 다르다: ${line:-로그 없음}"; fi
line=$(aop_log no_cert)
# nginx는 값이 없는 변수를 빈 문자열이 아니라 -로 찍는다.
if echo "$line" | grep -Eq ' cvr=- cv=NONE$'; then pass "로그에 인증서가 없는 요청은 cv=NONE으로 남는다"; else fail "인증서 없는 요청 로그가 다르다: ${line:-로그 없음}"; fi
line=$(aop_log other_cert)
if echo "$line" | grep -q ' cv=FAILED'; then pass "로그에 믿지 않는 CA의 인증서는 cv=FAILED로 남는다"; else fail "다른 CA 인증서 요청 로그가 다르다: ${line:-로그 없음}"; fi

set_mode on || fail "on으로 nginx가 뜨지 않는다"
if [ "$(aop_status no_cert)" = 400 ]; then pass "on: 인증서가 없으면 400으로 거절한다 (/healthz도 마찬가지)"; else fail "on: 인증서 없는 요청이 거절되지 않았다: $(aop_status no_cert)"; fi
if [ "$(aop_status no_cert /)" = 400 ]; then pass "on: 인증서가 없으면 api로 가는 경로도 400이다"; else fail "on: 인증서 없는 요청이 api 경로에서 거절되지 않았다: $(aop_status no_cert /)"; fi
if [ "$(aop_status our_cert)" = 200 ] && [ "$(aop_status our_cert /)" = 200 ]; then pass "on: 믿는 CA가 서명한 인증서로는 200이다"; else fail "on: 믿는 CA의 인증서로 200이 아니다 (/healthz $(aop_status our_cert), / $(aop_status our_cert /))"; fi
if [ "$(aop_status other_cert)" = 400 ]; then pass "on: 다른 CA가 서명한 인증서는 400으로 거절한다"; else fail "on: 다른 CA의 인증서가 거절되지 않았다: $(aop_status other_cert)"; fi
# 포트 80은 TLS가 아니라 인증서를 볼 수 없다. 운영자 접속(127.0.0.1)과 Docker 헬스체크가 쓰는 경로라 영향이 없어야 한다.
if [ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "$URL/healthz")" = 200 ]; then pass "on: 포트 80(운영자와 헬스체크용)은 영향받지 않는다"; else fail "on: 포트 80 /healthz가 200이 아니다"; fi
# nginx 멈춤 알림(nginx-down)은 이 경로를 본다. on에서 실패로 나오면 nginx가 살아 있어도 알림이 울린다(#84).
out=$($DC exec -T nginx wget -q -O - "http://blackbox:9115/probe?module=http_2xx&target=http://nginx:80/healthz" 2> /dev/null)
if [ "$(metric "$out" probe_success)" = 1 ]; then pass "on: nginx 멈춤 알림이 보는 포트 80 probe는 성공한다"; else fail "on: 포트 80 probe가 성공하지 않았다: ${out:-응답 없음}"; fi
# blackbox probe는 클라이언트 인증서를 내밀지 못하므로 on에서는 400을 받아 probe_success가 0이 된다. 알림 규칙이 보는 만료일 지표는 그대로여야 한다.
out=$(probe "https://nginx:443/healthz"); want=$(not_after "$CERT_DIR/fullchain.pem"); seen=$(metric "$out" probe_ssl_earliest_cert_expiry)
if [ "$(metric "$out" probe_success)" = 0 ]; then pass "on: 인증서 없이 접속하는 blackbox probe는 실패(probe_success 0)로 나온다"; else fail "on: probe_success가 0이 아니다: '$(metric "$out" probe_success)' (HTTP 상태 $(metric "$out" probe_http_status_code))"; fi
if [ -n "$seen" ] && [ "$(python3 -c "print(int(float('$seen')))")" = "$want" ]; then pass "on: probe가 실패해도 만료일 지표는 서버 인증서의 만료일과 같다 ($want)"; else fail "on: 만료일 지표가 다르거나 없다 (읽은 값: ${seen:-없음}, 기대: $want)"; fi

set_mode off || fail "off로 nginx가 뜨지 않는다"
if [ "$(aop_status no_cert)" = 200 ]; then pass "off: 인증서를 요구하지 않는다 (문제가 생겼을 때 끄는 용도)"; else fail "off: 인증서 없는 요청이 200이 아니다: $(aop_status no_cert)"; fi

echo "[19] 공개 조회 캐시 (#69)"
TRAINS=/api/v1/stations/K312/trains
# 응답을 "캐시상태 api가 받은 요청ID"로 줄인다. api가 받은 요청 ID가 같으면 api를 다시 부르지 않은 것이다.
summary() { tr -d '\r' | awk 'tolower($1)=="x-cache-status:"{cache=$2} match($0, /request_id=[0-9a-f]+/){id=substr($0, RSTART+11, RLENGTH-11)} END{print (cache ? cache : "-"), id}'; }
# 요청마다 IP를 바꿔서 읽기 한도에 걸리지 않게 한다. 사용: cget 경로 [curl 옵션...]
cget() { local path=$1; shift; ec -s -m 10 -i -H "CF-Connecting-IP: 198.51.100.$((RANDOM % 250 + 1))" "$@" "$EURL$path" | summary; }
same_id() { [ -n "${1#* }" ] && [ "${1#* }" = "${2#* }" ]; }
# 같은 요청을 두 번 보내 api가 두 번 다 받았는지 본다. 사용: not_cached 설명 경로 [curl 옵션...]
not_cached() {
    local label=$1 path=$2; shift 2
    local first second; first=$(cget "$path" "$@"); second=$(cget "$path" "$@")
    if [ -n "${first#* }" ] && [ -n "${second#* }" ] && ! same_id "$first" "$second"; then pass "$label"; else fail "$label: 두 응답이 같거나 비었다 ($first / $second)"; fi
}

first=$(cget "$TRAINS?direction=YONGMUN"); second=$(cget "$TRAINS?direction=YONGMUN")
if [ "${first%% *}" = MISS ] && [ "${second%% *}" = HIT ] && same_id "$first" "$second"; then pass "같은 역과 방면은 MISS 다음 HIT이고 api를 한 번만 부른다"; else fail "캐시되지 않는다 ($first / $second)"; fi
other=$(cget "$TRAINS?direction=MUNSAN")
if [ "${other%% *}" = MISS ]; then pass "방면이 다르면 따로 저장한다"; else fail "다른 방면이 같은 캐시를 쓴다 ($other)"; fi
padded=$(cget "$TRAINS?x=$RANDOM&direction=YONGMUN&y=1")
if [ "${padded%% *}" = HIT ] && same_id "$first" "$padded"; then pass "모르는 쿼리를 붙여도 같은 캐시를 쓴다"; else fail "모르는 쿼리로 캐시를 피해 간다 ($padded)"; fi
# nginx는 쿼리 이름의 대소문자를 가리지 않고 앱은 가린다. 앱이 원래 쿼리를 받으면 다른 방면의 응답이 이 방면의 캐시에 저장된다.
body=$(ec -s -m 10 "$EURL/api/v1/stations/K313/trains?Direction=MUNSAN&direction=YONGMUN")
if echo "$body" | grep -q 'query=direction=MUNSAN$'; then pass "캐시 키로 쓴 방면만 api에 전달한다"; else fail "캐시 키와 api가 받은 쿼리가 다르다: $body"; fi
list1=$(cget /api/v1/stations); list2=$(cget "/api/v1/stations?x=1")
if [ "${list2%% *}" = HIT ] && same_id "$list1" "$list2"; then pass "역 목록도 저장하고 쿼리는 무시한다"; else fail "역 목록이 캐시되지 않는다 ($list1 / $list2)"; fi

hdr=$(mktemp); ec -s -m 10 -o /dev/null -D - "$EURL$TRAINS?direction=YONGMUN" > "$hdr"
rid=$(header "$hdr" x-request-id)
if [[ "$rid" =~ ^[0-9a-f]{32}$ ]] && [ "$rid" != "${first#* }" ] && [ "$(grep -ci '^x-request-id' "$hdr")" -eq 1 ]; then pass "캐시가 준 응답에도 이 요청의 X-Request-ID가 한 번만 붙는다"; else fail "캐시 응답의 요청 ID가 다르다: ${rid:-없음}"; fi
if log_line "$rid" | grep -q 'upstream=- cache=HIT'; then pass "접근 로그에 cache=HIT가 남는다"; else fail "접근 로그에 HIT가 없다: $(log_line "$rid")"; fi
rm -f "$hdr"

not_cached "오류 응답(404, no-store)은 저장하지 않는다" "/api/v1/stations/NONE/trains?direction=YONGMUN"
not_cached "private 응답은 저장하지 않는다" "/api/v1/stations/PRIVATE/trains?direction=YONGMUN"
not_cached "Set-Cookie가 있는 응답은 저장하지 않는다" "/api/v1/stations/COOKIE/trains?direction=YONGMUN"
not_cached "정한 경로 밖은 앱이 public을 붙여도 저장하지 않는다" /api/v1/devices/me
not_cached "쓰기 요청의 응답은 저장하지 않는다" "$TRAINS?direction=YONGMUN" -X POST

# 응답이 늦은 역에 동시에 20개를 보내고 캐시 상태를 센다.
crowd() { $DC exec -T edge-client sh -c "for i in \$(seq 1 20); do curl -s -m 10 -o /dev/null -D - -H \"CF-Connecting-IP: 198.51.100.\$i\" '$EURL/api/v1/stations/SLOW/trains?direction=YONGMUN' & done; wait" | tr -d '\r' | awk 'tolower($1)=="x-cache-status:"{print $2}'; }
# 서버 전체 동시 연결 한도(시험 값 5)에 걸리지 않게 이 시험만 운영 기본값으로 띄운다.
LIMIT_CONN_TOTAL=400 set_mode off || fail "연결 한도를 늘려 nginx가 뜨지 않는다"
states=$(crowd)
if [ "$(echo "$states" | count MISS)" -eq 1 ] && [ "$(echo "$states" | count HIT)" -eq 19 ]; then pass "캐시가 비었을 때 동시에 20개가 와도 api는 하나만 받는다"; else fail "빈 캐시에 요청이 몰린다: $(echo "$states" | sort | uniq -c | tr -s ' \n' ' ')"; fi
sleep 3
states=$(crowd)
if [ "$(echo "$states" | count EXPIRED)" -eq 1 ] && [ "$(echo "$states" | count UPDATING)" -eq 19 ]; then pass "캐시가 만료된 순간 동시에 20개가 와도 api는 하나만 받는다"; else fail "만료된 캐시에 요청이 몰린다: $(echo "$states" | sort | uniq -c | tr -s ' \n' ' ')"; fi

# 배포 뒤 스모크는 nginx 컨테이너 안에서 부른다. 캐시가 답하면 새 api가 고장 나도 통과한다.
cget "$TRAINS?direction=YONGMUN" > /dev/null
inside() { $DC exec -T nginx curl -s -m 10 -i "http://127.0.0.1$TRAINS?direction=YONGMUN" | summary; }
one=$(inside); two=$(inside); after=$(cget "$TRAINS?direction=YONGMUN")
if [ "${one%% *}" = BYPASS ] && ! same_id "$one" "$two"; then pass "nginx 컨테이너 안에서 부르면 캐시를 건너뛴다"; else fail "스모크가 캐시된 응답을 본다 ($one / $two)"; fi
if same_id "$two" "$after"; then pass "건너뛴 응답으로 캐시를 새로 채운다"; else fail "캐시가 옛 응답을 계속 준다 ($two / $after)"; fi

echo "[20] 처리하던 api가 응답 없이 죽었을 때 쓰기 요청"
# api가 이미 처리했을 수 있어서 다시 보내면 두 번 처리된다. 읽기를 새 주소 목록으로 다시 시도하는 @retry_read에 쓰기가 섞이지 않는지 본다.
code=$(curl -s -m 10 -o /dev/null -w '%{http_code}' -X POST "$URL/drop")
received=$($DC logs api 2>/dev/null | grep -c '"POST /drop')
if [ "$code" = 502 ] && [ "$received" -eq 1 ]; then pass "502를 주고 api는 한 번만 받는다"; else fail "상태 코드 $code, api가 ${received}번 받았다"; fi

if [ "$failures" -eq 0 ]; then
    echo "nginx 시험 통과"
else
    echo "nginx 시험 실패 ($failures)"
    exit 1
fi
