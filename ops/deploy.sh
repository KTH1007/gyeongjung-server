#!/usr/bin/env bash
# 이미지 태그(커밋 해시)를 받아 서버에 배포한다. 새 버전이 확인을 통과하지 못하면 이전 이미지로 되돌린다.
# PREVIOUS_COMMIT(ops/release.sh가 넘긴다)이 있으면 되돌릴 때 서버의 설정 파일도 그 커밋으로 맞춘다.
# api 서비스가 있으면 worker 등은 한꺼번에 교체하고 api는 그 뒤에 ops/rolling.sh로 한 개씩 교체한다.
# 사용법: IMAGE_REGISTRY=ghcr.io/<소유자> ops/deploy.sh <태그>
# 종료 코드: 0 성공, 2 입력 오류, 10 배포 전 단계 실패(아무것도 바꾸지 않음),
#            20 새 버전이 실패해서 이전 이미지로 되돌림, 30 되돌림도 실패했거나 되돌릴 이전 버전이 없음(수동 조치 필요)
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

tag=${1:-}
if ! [[ $tag =~ ^[0-9a-f]{7,40}$ ]]; then
    echo "태그는 소문자 16진수 7~40자(커밋 해시)여야 한다: '${tag}'" >&2
    exit 2
fi
if [ -z "${IMAGE_REGISTRY:-}" ]; then
    echo "IMAGE_REGISTRY가 필요하다 (예: ghcr.io/소유자)" >&2
    exit 2
fi

# 스모크처럼 프로젝트를 고정하지 않는 하위 스크립트의 compose 호출도 같은 프로젝트를 보게 한다.
export COMPOSE_PROJECT_NAME=gyeongjung

poll=${DEPLOY_POLL_SECONDS:-5}
health_attempts=${HEALTH_ATTEMPTS:-36}
# 재시도 창 (시도 횟수 - 1) x poll은 Prometheus 수집 주기(15초)의 세 배 이상으로 잡는다. 새 worker가 뜨는 중에 수집이 한 번 실패하면
# 다음 수집까지 한 주기, 그 수집의 timeout, 여유 한 번이 필요하다. 새 worker의 첫 서울 호출이 일시적으로 실패하면 다음 호출을
# 봐야 해서 가장 긴 호출 간격(90초)보다도 길어야 한다. 둘 다 DeployScriptTest가 확인한다.
smoke_attempts=${SMOKE_ATTEMPTS:-20}
smoke_command=${SMOKE_COMMAND:-ops/smoke.sh}
prune_command=${PRUNE_COMMAND:-ops/prune-images.sh}
backup_timeout=${DEPLOY_BACKUP_TIMEOUT_SECONDS:-600}
rolling_command=${ROLLING_COMMAND:-ops/rolling.sh}
sync_command=${SYNC_COMMAND:-ops/sync-repo.sh}

new_app="$IMAGE_REGISTRY/gyeongjung-server:$tag"
new_backup="$IMAGE_REGISTRY/gyeongjung-backup:$tag"

compose() { docker compose -p gyeongjung "$@"; }

# 서버에서 이미지를 빌드하면 같은 서버의 다른 서비스의 CPU와 메모리를 빼앗는다. 이미지는 CI에서 만들어 받아 온다.
compose_up() {
    if [ "$has_api" -eq 1 ]; then
        # 서비스 이름 목록이라 따옴표 없이 풀어서 넘긴다.
        # shellcheck disable=SC2086
        APP_IMAGE=$1 BACKUP_IMAGE=$2 docker compose -p gyeongjung up -d --no-build $others
    else
        APP_IMAGE=$1 BACKUP_IMAGE=$2 docker compose -p gyeongjung up -d --no-build
    fi
}

# 실행 중인 컨테이너가 쓰는 이미지가 이전 버전이다. 별도 상태 파일을 두지 않아서 현실과 어긋날 일이 없다.
running_image() { # 서비스 이름
    local cid
    cid=$(compose ps -q "$1" 2>/dev/null)
    [ -n "$cid" ] && docker inspect -f '{{.Config.Image}}' "$cid"
}

# 서비스가 healthy가 될 때까지 기다린다. unhealthy이면 바로, 시간 안에 준비되지 않아도 실패한다.
wait_healthy() { # 서비스 이름
    local cid status attempt=1
    while [ "$attempt" -le "$health_attempts" ]; do
        cid=$(compose ps -q "$1" 2>/dev/null)
        status=$([ -n "$cid" ] && docker inspect -f '{{.State.Health.Status}}' "$cid" 2>/dev/null)
        case "$status" in
            healthy) return 0 ;;
            unhealthy)
                echo "$1가 unhealthy다" >&2
                return 1
                ;;
        esac
        sleep "$poll"
        attempt=$((attempt + 1))
    done
    echo "$1가 시간 안에 healthy가 되지 않았다" >&2
    return 1
}

# 스모크는 worker와 Prometheus만 본다. nginx가 설정 오류로 못 뜨면 외부 접속이 끊긴 채 배포가 성공으로 끝난다.
# 실패하면 롤백이 nginx를 이전 설정으로 다시 만들어 이 컨테이너의 로그가 사라지므로 지금 남긴다. 접속 로그에는 방문자 IP가 있고
# 배포 로그는 공개라서, 전체는 서버에만 두고 배포 로그에는 설정 오류 줄만 보인다.
wait_nginx() {
    [ "$has_nginx" -eq 1 ] || return 0
    wait_healthy nginx && return 0
    local detail="$HOME/.gyeongjung/nginx-failed.log"
    mkdir -p "$HOME/.gyeongjung" && (umask 077 && compose logs --no-color --no-log-prefix --tail 200 nginx > "$detail" 2>&1)
    # 접속 로그의 요청 주소에도 [emerg]를 적을 수 있어서 줄 앞의 오류 로그 형식으로 고른다.
    grep -E '^(nginx: |[0-9/]+ [0-9:]+ )\[emerg\]' "$detail" >&2
    echo "nginx 로그 전체는 서버의 ~/.gyeongjung/nginx-failed.log에 있다" >&2
    return 1
}

# Prometheus가 새 worker를 다시 긁기까지 몇 초 걸려서 스모크는 처음 몇 번 실패할 수 있다.
run_smoke() {
    local attempt=1
    while true; do
        echo "스모크 (${attempt}/${smoke_attempts})"
        "$smoke_command" && return 0
        [ "$attempt" -ge "$smoke_attempts" ] && return 1
        sleep "$poll"
        attempt=$((attempt + 1))
    done
}

# 실패한 이미지 하나를 지운다. 지금 쓰는 이미지(같은 태그를 다시 배포한 경우)는 지우지 않고, 실패해도 무시한다.
remove_failed_image() { # 지울 이미지, 지금 쓰는 이미지
    [ "$1" != "$2" ] && docker rmi "$1" > /dev/null
    return 0
}

# worker가 먼저 올라와 Flyway가 끝난 뒤에 api를 한 개씩 교체한다. api가 없으면 할 일이 없다.
roll_api() { # 앱 이미지, 백업 이미지
    [ "$has_api" -eq 1 ] || return 0
    APP_IMAGE=$1 BACKUP_IMAGE=$2 "$rolling_command" api
}

# 지정한 이미지로 교체하고 준비될 때까지 기다린 뒤 api를 롤링하고 스모크로 확인한다.
release() { # 앱 이미지, 백업 이미지
    compose_up "$1" "$2" && wait_healthy worker && wait_nginx && roll_api "$1" "$2" && run_smoke
}

# 설정 파일에서 배포에 필요한 값을 읽는다. 되돌리면서 설정 파일이 바뀌면 다시 읽어야 한다.
load_config() {
    local service line config_hashes
    # api가 있으면 api만 롤링으로 교체하고 나머지는 한꺼번에 교체한다. compose가 api까지 한꺼번에 바꾸면 복제본이 모두 내려가는 순간이 생긴다.
    # 서비스 목록을 읽지 못하면 롤링해야 할지 알 수 없으므로 실패로 끝낸다.
    if ! services=$(compose config --services 2>/dev/null); then
        echo "compose 설정을 읽지 못했다" >&2
        return 1
    fi
    has_api=0
    has_nginx=0
    others=""
    for service in $services; do
        if [ "$service" = api ]; then has_api=1; else others="$others $service"; fi
        if [ "$service" = nginx ]; then has_nginx=1; fi
    done

    # 마운트한 설정 파일의 내용 해시를 서비스별 환경변수로 내보낸다. compose 파일이 이 값을 서비스 라벨로 달아서, 설정 파일 내용만 바뀐
    # 서비스도 `up -d`에서 다시 만들어진다(파일 하나를 마운트한 컨테이너는 파일이 바뀌어도 옛 내용을 보고, Grafana는 시작 때만 읽는다. #63).
    if ! config_hashes=$(ops/config-hash.sh --env); then
        echo "설정 파일의 해시를 계산하지 못했다" >&2
        return 1
    fi
    while IFS= read -r line; do export "$line"; done <<< "$config_hashes"
}

# 이전 버전이 쓰던 설정 파일로 되돌린다. 되돌리지 못하면 지금 설정 그대로 이미지만 되돌린다.
restore_config() {
    [ -n "${PREVIOUS_COMMIT:-}" ] || return 0
    if ! "$sync_command" "$PREVIOUS_COMMIT" || ! load_config; then
        echo "설정 파일을 되돌리지 못했다. 이미지만 되돌린다: $PREVIOUS_COMMIT" >&2
    fi
}

if ! load_config; then
    echo "아무것도 바꾸지 않고 멈춘다" >&2
    exit 10
fi

previous_app=$(running_image worker)
previous_backup=$(running_image backup)

# 1. 이미지를 먼저 받는다. 받지 못하면 백업도 하지 않고, 실행 중인 컨테이너를 건드리지 않고 멈춘다.
for image in "$new_app" "$new_backup"; do
    echo "이미지 받기: $image"
    if ! docker pull "$image"; then
        echo "이미지를 받지 못해서 배포하지 않는다: $image" >&2
        exit 10
    fi
done

# 2. 배포 직전 백업. 이미지를 받는 동안 쌓인 변경이 빠지지 않게 교체 직전에 한다.
#    mysql이 아직 없는 첫 배포는 백업할 것이 없다. 멈춰 있는 mysql을 첫 배포로 보지 않게 -a로 찾는다.
#    시간 상한이 없으면 백업이 멈췄을 때 배포 락을 계속 쥐어 롤백까지 막힌다.
if [ -n "$(compose ps -aq mysql 2>/dev/null)" ]; then
    echo "배포 직전 백업"
    compose exec -T backup timeout -k 10 "$backup_timeout" /ops/backup/backup.sh
    case $? in
        0) ;;
        3) echo "서버 안 백업은 저장됐고 뒤처리만 실패해서 배포를 계속한다. 백업 알림을 확인한다" >&2 ;;
        *)
            echo "배포 직전 백업에 실패해서 배포하지 않는다" >&2
            exit 10
            ;;
    esac
else
    echo "mysql이 아직 없는 첫 배포라 백업을 건너뛴다"
fi

# 3. 교체하고 확인한다.
echo "배포: $new_app"
if release "$new_app" "$new_backup"; then
    echo "배포 성공"
    # 정리는 덤이다. 실패해도 배포는 성공이다.
    "$prune_command" || echo "이미지 정리에 실패했지만 배포는 성공했다" >&2
    exit 0
fi

# 4. 확인에 실패하면 이전 이미지로 되돌린다. DB 마이그레이션이 호환되지 않으면 이미지만으로는 부족하다.
echo "배포 후 확인에 실패했다" >&2
if [ -z "$previous_app" ]; then
    echo "되돌릴 이전 버전이 없다. 원인을 조사할 수 있게 컨테이너를 그대로 둔다 (docker compose -p gyeongjung logs worker)" >&2
    exit 30
fi

echo "이전 버전으로 되돌린다: $previous_app"
rollback_backup=${previous_backup:-$new_backup}
restore_config
if release "$previous_app" "$rollback_backup"; then
    # 실패한 이미지가 "남길 2개" 자리를 차지해서 마지막 정상 이미지가 정리되지 않게 지운다.
    remove_failed_image "$new_app" "$previous_app"
    remove_failed_image "$new_backup" "$rollback_backup"
    echo "이전 버전으로 되돌렸다. 이번 배포는 실패했다. 스키마가 호환되지 않으면 docs/runbook.md의 복구 절차로 배포 직전 백업을 복원한다" >&2
    exit 20
fi
echo "되돌림도 실패했다. 수동 조치가 필요하다 (docs/runbook.md)" >&2
exit 30
