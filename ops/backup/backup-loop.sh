#!/usr/bin/env bash
# backup 컨테이너의 시작 명령. 시작하자마자 한 번 백업하고, 이후 매일 01:10, 07:10, 13:10, 19:10(UTC)에 백업한다.
# 한국 시간으로는 10:10, 16:10, 22:10, 04:10이다. 인자로 --next <epoch>를 주면 그 다음 실행 시각만 출력하고 끝난다.
# 백업 한 번에 시간 상한을 둔다. mysqldump나 서버 밖 복사가 응답 없이 멈추면 루프가 그 자리에 머물러 다음 일정의 백업이 시작되지
# 못하고, 사람이 컨테이너를 다시 시작할 때까지 풀리지 않기 때문이다. 상한을 넘겨도 따로 알리지 않는다. 계속 실패하면 12시간 넘게
# 성공 없음 알림(backup-stale)이 울린다.
set -uo pipefail

BACKUP_DIR=${BACKUP_DIR:-/backups}
# 시험이 가짜 백업으로 바꿔 끼운다.
BACKUP_COMMAND=${BACKUP_COMMAND:-/ops/backup/backup.sh}
BACKUP_TIMEOUT_SECONDS=${BACKUP_TIMEOUT_SECONDS-1800}
# TERM을 무시하는 프로세스를 끝내려는 안전망이다.
BACKUP_KILL_AFTER_SECONDS=${BACKUP_KILL_AFTER_SECONDS:-10}
# 하루(86400초) 안에서의 실행 시각(초): 01:10, 07:10, 13:10, 19:10
SCHEDULE_OFFSETS="4200 25800 47400 69000"

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) $*"; }

# $1(epoch 초)보다 뒤인 가장 가까운 실행 시각을 출력한다. 정확히 같은 시각이면 다음 실행을 가리킨다.
next_run() {
    now=$1
    day_start=$((now - now % 86400))
    for offset in $SCHEDULE_OFFSETS; do
        candidate=$((day_start + offset))
        if [ "$candidate" -gt "$now" ]; then
            echo "$candidate"
            return
        fi
    done
    echo $((day_start + 86400 + 4200))
}

if [ "${1:-}" = "--next" ]; then
    case "${2:-}" in
        '' | *[!0-9]*)
            echo "사용법: backup-loop.sh --next <epoch 초>" >&2
            exit 2
            ;;
    esac
    next_run "$2"
    exit 0
fi

# timeout은 상한을 넘기면 124(TERM으로 끝남), KILL까지 갔으면 137로 끝난다.
# 강제로 끝난 백업의 .partial 파일은 다음 시작 때까지 디스크를 쓰므로 치운다. 동시에 도는 배포 직전 백업의 파일을 지우지 않게
# 그 백업의 시간 상한(10분, ops/deploy.sh)보다 오래 쓰이지 않은 것만 고른다. 방금 끝난 것은 아직 새것이라, 성공한 백업 뒤에도 매번 본다.
run_backup() {
    timeout -k "$BACKUP_KILL_AFTER_SECONDS" "$BACKUP_TIMEOUT_SECONDS" "$BACKUP_COMMAND"
    code=$?
    if [ "$code" -eq 124 ] || [ "$code" -eq 137 ]; then
        log "백업이 ${BACKUP_TIMEOUT_SECONDS}초(시간 상한)를 넘겨 중단했다. 다음 일정에 다시 시도한다"
    elif [ "$code" -ne 0 ]; then
        log "백업이 실패했다. 다음 일정에 다시 시도한다"
    fi
    find "$BACKUP_DIR" -maxdepth 1 -name '.gyeongjung-*.partial' -mmin +15 -delete
}

case "$BACKUP_TIMEOUT_SECONDS" in
    '' | 0* | *[!0-9]*)
        echo "BACKUP_TIMEOUT_SECONDS는 1 이상의 정수(초)여야 한다: '${BACKUP_TIMEOUT_SECONDS}'" >&2
        exit 2
        ;;
esac

sleep_pid=""
# 컨테이너가 멈출 때(SIGTERM) 대기 중이면 바로 끝낸다. 백업 중이면 그 백업이 끝난 뒤 처리된다.
trap '[ -n "$sleep_pid" ] && kill "$sleep_pid" 2>/dev/null; log "종료 신호를 받아 멈춘다"; exit 0' TERM INT

log "백업 서비스 시작: 지금 한 번 백업하고 이후 01:10, 07:10, 13:10, 19:10(UTC)에 백업한다"
# 컨테이너가 중간에 강제 종료됐을 때 남은 반쪽 파일을 치운다.
rm -f "${BACKUP_DIR}"/.gyeongjung-*.partial
run_backup

while true; do
    now=$(date -u +%s)
    target=$(next_run "$now")
    log "다음 백업까지 $((target - now))초 ($(date -u -d "@${target}" '+%Y-%m-%d %H:%M UTC'))"
    sleep $((target - now)) &
    sleep_pid=$!
    wait "$sleep_pid"
    sleep_pid=""
    run_backup
done
