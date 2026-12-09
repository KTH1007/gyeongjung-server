#!/usr/bin/env bash
# slowlog-rotate 컨테이너의 시작 명령. MySQL이 쓰는 슬로우 로그(slow.log)가 정한 크기를 넘으면 보관본으로 복사하고 원본을 비운다.
# MySQL에는 로그 크기나 기간을 제한하는 기능이 없어서 밖에서 회전시킨다. 파일 이름을 바꾸고 FLUSH SLOW LOGS로 새 파일을 열게 하는
# 방식은 MySQL 권한(RELOAD)이 필요한데 앱 계정에 없고 root 비밀번호는 매번 임의라서, 파일을 열어 둔 채 내용만 비우는 방식을 쓴다.
# 복사와 비우기 사이에 들어온 기록은 사라질 수 있다. 느린 쿼리 기록이라 허용한다.
# 사용법: slowlog-rotate.sh [--once]   --once는 한 번만 확인하고 끝낸다(시험). 잠금이 없어서 돌고 있는 서비스와 함께 쓰면 같은 파일을
#         동시에 바꿀 수 있으므로 서비스가 멈춘 상태에서만 쓴다.
# 종료 코드: 0 성공, 1 --once에서 회전에 실패, 2 설정 오류
set -uo pipefail

SLOWLOG_DIR=${SLOWLOG_DIR:-/slowlog}
SLOWLOG_MAX_MB=${SLOWLOG_MAX_MB-20}
SLOWLOG_KEEP=${SLOWLOG_KEEP-2}
SLOWLOG_MAX_AGE_DAYS=${SLOWLOG_MAX_AGE_DAYS-14}
SLOWLOG_CHECK_SECONDS=${SLOWLOG_CHECK_SECONDS-300}
LOG_FILE="${SLOWLOG_DIR}/slow.log"

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

for name in SLOWLOG_MAX_MB SLOWLOG_KEEP SLOWLOG_MAX_AGE_DAYS SLOWLOG_CHECK_SECONDS; do
    value=${!name}
    case "$value" in
        '' | 0* | *[!0-9]*)
            echo "${name}은 1 이상의 정수여야 한다: '${value}'" >&2
            exit 2
            ;;
    esac
done

# 어느 단계에서든 실패하면 원본을 비우지 않는다. 보관본이 만들어지지 않았는데 비우면 그 기록이 사라진다.
fail_rotate() {
    log "회전에 실패했다: $1 원본을 비우지 않았다"
    rm -f "${LOG_FILE}.new"
}

rotate() {
    local i old number
    if ! cp "$LOG_FILE" "${LOG_FILE}.new"; then
        fail_rotate "보관본으로 복사하지 못해"
        return 1
    fi
    for ((i = SLOWLOG_KEEP - 1; i >= 1; i--)); do
        if [ -e "${LOG_FILE}.${i}" ] && ! mv "${LOG_FILE}.${i}" "${LOG_FILE}.$((i + 1))"; then
            fail_rotate "보관본 ${i}번을 옮기지 못해"
            return 1
        fi
    done
    if ! mv "${LOG_FILE}.new" "${LOG_FILE}.1"; then
        fail_rotate "새 보관본으로 바꾸지 못해"
        return 1
    fi
    # 보관 개수를 줄이면 그보다 큰 번호의 파일이 남는다. 개수가 용량 상한이라서 함께 지운다.
    for old in "${LOG_FILE}".[0-9]*; do
        number=${old##*.}
        case "$number" in *[!0-9]*) continue ;; esac
        if [ "$number" -gt "$SLOWLOG_KEEP" ]; then
            rm -f "$old"
        fi
    done
    if ! : > "$LOG_FILE"; then
        log "회전에 실패했다: 보관본은 만들었지만 원본을 비우지 못했다"
        return 1
    fi
}

# 지금 쓰는 파일(slow.log)은 이름에 숫자가 없어서 기간으로 지워지지 않는다.
expire() {
    find "$SLOWLOG_DIR" -maxdepth 1 -name 'slow.log.[0-9]*' -mmin +$((SLOWLOG_MAX_AGE_DAYS * 1440)) -print -delete |
        while IFS= read -r old; do
            log "${SLOWLOG_MAX_AGE_DAYS}일이 지난 보관본을 지웠다: $(basename "$old")"
        done
}

# MySQL이 첫 느린 쿼리를 기록하기 전에는 파일이 없을 수 있다.
check_once() {
    local size status=0
    if [ -f "$LOG_FILE" ]; then
        size=$(($(wc -c < "$LOG_FILE")))
        if [ "$size" -gt $((SLOWLOG_MAX_MB * 1024 * 1024)) ]; then
            if rotate; then
                log "슬로우 로그가 ${SLOWLOG_MAX_MB}MB를 넘어 회전했다(보관본 ${SLOWLOG_KEEP}개까지 남긴다)"
            else
                status=1
            fi
        fi
    fi
    expire
    return $status
}

if [ "${1:-}" = "--once" ]; then
    check_once
    exit $?
fi

sleep_pid=""
# 컨테이너가 멈출 때(SIGTERM) 대기 중이면 다음 확인을 기다리지 않고 바로 끝낸다.
trap '[ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null; log "종료 신호를 받아 멈춘다"; exit 0' TERM INT

log "슬로우 로그 회전 시작: ${SLOWLOG_CHECK_SECONDS}초마다 확인해서 ${SLOWLOG_MAX_MB}MB를 넘으면 회전하고, 보관본은 ${SLOWLOG_KEEP}개까지 ${SLOWLOG_MAX_AGE_DAYS}일 동안 남긴다"
while true; do
    check_once
    sleep "$SLOWLOG_CHECK_SECONDS" &
    sleep_pid=$!
    wait "$sleep_pid"
    sleep_pid=""
done
