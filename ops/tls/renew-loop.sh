#!/bin/sh
# 갱신 컨테이너(certbot-renew)의 시작 명령. 시작하자마자 한 번 갱신을 시도하고 이후 RENEW_INTERVAL_SECONDS(기본 12시간)마다 반복한다.
# certbot renew는 만료가 30일보다 많이 남은 인증서는 건드리지 않으므로 자주 돌려도 인증서를 낭비하지 않는다.
# 갱신이 실패하면 디스코드로 알린다. 알림 전송이 실패해도 루프는 계속 돈다. RENEW_MAX_RUNS는 시험에서 횟수를 정할 때만 쓴다(0이면 계속).
# 갱신된 인증서를 볼륨에 넣는 일은 발급 때 certbot이 저장해 둔 배포 훅(deploy-hook.sh)이 하고, nginx 재로드는 nginx가 스스로 한다.
set -u

interval=${RENEW_INTERVAL_SECONDS:-43200}
max_runs=${RENEW_MAX_RUNS:-0}
environment_name=${ENVIRONMENT_NAME:-local}
# 아래 세 값은 시험에서만 바꾼다.
letsencrypt_dir=${LETSENCRYPT_DIR:-/etc/letsencrypt}
certs_dir=${CERTS_DIR:-/certs}
hook=${DEPLOY_HOOK:-/hooks/deploy-hook.sh}

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

# 알림 전송이 실패해도 항상 0으로 끝난다. 메시지에는 웹훅 주소와 certbot 출력을 넣지 않는다.
# 파이썬 기본 User-Agent는 Discord 앞단이 막는 경우가 있어 직접 정한다.
notify() {
    if [ -z "${DISCORD_WEBHOOK_URL:-}" ]; then
        log "디스코드 웹훅이 없어 알림을 보내지 못했다: $1"
        return 0
    fi
    MESSAGE="[${environment_name}] $1" python3 -c '
import json, os, urllib.request
request = urllib.request.Request(
    os.environ["DISCORD_WEBHOOK_URL"],
    data=json.dumps({"content": os.environ["MESSAGE"]}, ensure_ascii=False).encode("utf-8"),
    headers={"Content-Type": "application/json", "User-Agent": "gyeongjung-certbot-renew"},
)
urllib.request.urlopen(request, timeout=10)
' > /dev/null 2>&1 || log "디스코드 알림 전송에 실패했다"
    return 0
}

# certbot은 배포 훅이 실패해도 갱신을 성공으로 처리해서, 새 인증서를 받아 두고도 볼륨에는 못 넣은 채 다음 갱신 때까지 지나갈 수 있다.
# 그래서 갱신 결과와 따로 매 주기마다 볼륨의 파일이 최신 인증서와 같은지 보고, 다르면 훅으로 다시 넣고 못 넣으면 알린다.
# 스테이징 인증서는 넣지 않는다. 인증서가 하나(서버 도메인 하나)라고 보고 같은 두 파일과 비교한다.
sync_certs() {
    for lineage in "$letsencrypt_dir"/live/*; do
        [ -d "$lineage" ] || continue
        name=$(basename "$lineage")
        case $name in *-staging) continue ;; esac
        if cmp -s "$lineage/fullchain.pem" "$certs_dir/fullchain.pem" \
            && cmp -s "$lineage/privkey.pem" "$certs_dir/privkey.pem"; then
            continue
        fi
        log "볼륨의 인증서가 최신이 아니라 다시 넣는다: ${name}"
        if ! RENEWED_LINEAGE=$lineage CERTS_DIR=$certs_dir sh "$hook"; then
            log "인증서를 볼륨에 넣지 못했다: ${name}"
            notify "새 인증서는 받았지만 볼륨에 넣지 못했다(nginx는 옛 인증서를 계속 쓴다). 서버에서 docker compose logs certbot-renew로 확인한다"
        fi
    done
}

child=""
# 컨테이너가 멈출 때(SIGTERM) 대기나 갱신 중이어도 바로 끝낸다.
trap '[ -n "$child" ] && kill "$child" 2>/dev/null; log "종료 신호를 받아 멈춘다"; exit 0' TERM INT

log "갱신 서비스 시작: 지금 한 번 확인하고 이후 ${interval}초마다 확인한다"
runs=0
while true; do
    certbot renew --non-interactive --no-random-sleep-on-renew &
    child=$!
    wait "$child"
    status=$?
    child=""
    if [ "$status" -eq 0 ]; then
        log "갱신 확인을 마쳤다"
    else
        log "갱신에 실패했다(certbot 종료 코드 ${status})"
        notify "인증서 갱신에 실패했다(certbot 종료 코드 ${status}). 서버에서 docker compose logs certbot-renew로 확인한다"
    fi

    sync_certs

    runs=$((runs + 1))
    if [ "$max_runs" -gt 0 ] && [ "$runs" -ge "$max_runs" ]; then
        break
    fi
    sleep "$interval" &
    child=$!
    wait "$child"
    child=""
done
