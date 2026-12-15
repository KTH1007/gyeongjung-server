#!/usr/bin/env bash
# 서버 저장소의 파일을 배포할 커밋으로 맞추고(ops/sync-repo.sh) 그 커밋의 ops/deploy.sh로 배포한다(#61). 배포 락 안에서 돈다.
# 사용법: IMAGE_REGISTRY=ghcr.io/<소유자> ops/release.sh deploy|auto <태그>
#   deploy  사람이 누른 배포와 롤백. 항상 배포한다
#   auto    머지 뒤의 자동 배포. 도는 버전과 비교해 문서와 시험만 바뀌었거나 더 새롭지 않으면 배포하지 않는다
# 종료 코드: 4 배포할 변경이 없음(auto), 13 배포는 됐지만 이웃 컨테이너가 배포 전과 다름, 10 배포 전 단계 실패(서버 파일도 원래대로), 12 사전 점검이 막음(auto, 서버 파일도 원래대로),
#            30 서버 파일이 일부만 바뀌었을 수 있음(사람이 봐야 함), 2 입력 오류, 그 외는 ops/deploy.sh의 종료 코드
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

mode=${1:-}
tag=${2:-}
if ! [[ $mode =~ ^(deploy|auto)$ && $tag =~ ^[0-9a-f]{7,40}$ ]]; then
    echo "사용법: ops/release.sh deploy|auto <태그(커밋 해시 7~40자)>" >&2
    exit 2
fi

# 지금 도는 worker의 이미지 태그가 실제로 배포된 커밋이다. 서버 저장소의 HEAD는 관리자가 손으로 갱신했거나
# 문서만 바뀐 커밋으로 앞서 있을 수 있어서 기준으로 쓰지 않는다.
running_commit() {
    local cid image
    cid=$(docker compose -p gyeongjung ps -q worker 2> /dev/null)
    [ -n "$cid" ] || return 1
    image=$(docker inspect -f '{{.Config.Image}}' "$cid") || return 1
    git rev-parse --verify --quiet "${image##*:}^{commit}"
}

# 우리 프로젝트가 아닌 컨테이너(같은 서버의 이웃 서비스)의 상태를 한 줄씩 낸다. 배포 전후를 비교해 배포가 이웃을 건드렸는지 본다(#94).
# 줄: 프로젝트 라벨(없으면 -), ID, 상태, 시작 시각, 재시작 횟수, 요청한 포트, 실제로 받은 포트. 다시 시작, 다시 만들기, 멈춤, 포트 변경이 모두 드러난다.
# 요청한 호스트 포트가 비어 있으면(-p 127.0.0.1::80) docker가 고른 포트는 NetworkSettings.Ports에만 있다.
# docker 오류 메시지에는 이웃의 ID가 담기고 이 출력은 공개 로그로 가므로 버린다.
neighbor_snapshot() {
    local ids
    ids=$(docker ps -aq --no-trunc 2> /dev/null) || return 1
    [ -n "$ids" ] || return 0
    # shellcheck disable=SC2086 # ID는 공백 없는 16진수라 그대로 나눠 넘긴다
    docker inspect -f '{{with index .Config.Labels "com.docker.compose.project"}}{{.}}{{else}}-{{end}} {{.Id}} {{.State.Status}} {{.State.StartedAt}} {{.RestartCount}} {{json .HostConfig.PortBindings}} {{json .NetworkSettings.Ports}}' $ids 2> /dev/null \
        | awk '$1 != "gyeongjung"' | sort
}

# 공개 저장소라 워크플로 로그가 공개된다. 이웃의 이름, ID, 포트는 로그에 쓰지 않고 배포 사용자 홈에만 남긴다.
compare_neighbors() { # 배포 전 목록
    local after detail count changes changed added summary
    if ! after=$(neighbor_snapshot); then
        echo "컨테이너 목록을 읽지 못해서 이웃 컨테이너 비교를 건너뛴다" >&2
        return 0
    fi
    count=$(printf '%s' "$1" | grep -c .)
    if [ "$1" = "$after" ]; then
        echo "이웃 컨테이너 ${count}개가 배포 전과 같다"
        return 0
    fi
    # 이름 없이 개수만 공개한다. 다시 만들어진 컨테이너는 ID가 바뀌므로 "바뀌거나 사라짐"과 "새 컨테이너"에 하나씩 잡힌다.
    changed=$(comm -23 <(printf '%s\n' "$1" | sort) <(printf '%s\n' "$after" | sort) | grep -c .)
    added=$(comm -13 <(printf '%s\n' "$1" | awk 'NF { print $2 }' | sort) \
        <(printf '%s\n' "$after" | awk 'NF { print $2 }' | sort) | grep -c .)
    summary="배포 전 ${count}개 중 ${changed}개가 바뀌거나 사라짐, 새 컨테이너 ${added}개"
    detail="$HOME/.gyeongjung/neighbors-$(date -u +%Y%m%dT%H%M%SZ).txt"
    # 차이를 먼저 변수에 담아 diff의 "다르다"(1)와 파일 쓰기 실패를 섞지 않는다.
    changes=$(diff <(printf '%s\n' "$1") <(printf '%s\n' "$after"))
    if mkdir -p "$HOME/.gyeongjung" 2> /dev/null \
        && (umask 077 && printf '%s\n' "$changes" > "$detail") 2> /dev/null; then
        echo "이웃 컨테이너가 배포 전과 다르다(${summary}). 우리 배포 탓인지 이웃 스스로 바뀐 것인지 서버의 ~/.gyeongjung/$(basename "$detail")에서 본다" >&2
    else
        echo "이웃 컨테이너가 배포 전과 다르다(${summary}). 차이를 서버에 저장하지 못했다(배포 사용자 홈의 공간과 권한을 본다). 이웃 컨테이너를 지금 직접 본다" >&2
    fi
    return 1
}

# 서버가 하는 일을 바꾸지 않는 것이 확실한 경로만 뺀다. 모르는 경로가 바뀌었거나 비교에 실패하면 배포한다.
changes_deployment() { # 이전 커밋, 새 커밋
    ! git diff --quiet "$1" "$2" -- . ':(exclude)docs/*' ':(exclude)*.md' ':(exclude).github/*' \
        ':(exclude)*/src/test/*' ':(exclude)*/src/testFixtures/*'
}

original=$(git rev-parse HEAD) || exit 10
running=$(running_commit) || running=""

# 서버 파일을 원래 커밋으로 되돌린다. 되돌리지 못해 파일이 일부만 바뀌었을 수 있으면 30으로 끝낸다.
restore_original() {
    ops/sync-repo.sh "$original" && return 0
    [ $? -eq 5 ] && exit 30
    echo "서버 파일을 원래 커밋($original)으로 되돌리지 못했다" >&2
}

ops/sync-repo.sh "$tag"
case $? in
    0) synced=1 ;;
    3) synced=0 ;;
    5) exit 30 ;;
    *)
        echo "서버 파일을 배포할 커밋으로 맞추지 못해서 배포하지 않는다" >&2
        exit 10
        ;;
esac

if [ "$mode" = auto ] && [ -n "$running" ]; then
    if git merge-base --is-ancestor "$tag" "$running"; then
        echo "이미 배포된 버전이거나 더 옛 버전이라 배포하지 않는다: $tag (도는 버전 $running)"
        restore_original
        exit 4
    fi
    if ! changes_deployment "$running" "$tag"; then
        echo "문서와 시험만 바뀌어서 배포하지 않는다: $tag (도는 버전 $running)"
        exit 4
    fi
fi

# 자동 배포의 사전 점검. 수동 배포는 러너가 배포 요청 전에 따로 한다(DEPLOY_SKIP_PREFLIGHT로 건너뛸 수 있게).
if [ "$mode" = auto ] && ! ops/preflight.sh "$tag"; then
    echo "사전 점검에서 막혀서 배포하지 않는다" >&2
    [ "$synced" -eq 1 ] && restore_original
    exit 12
fi

# 실패하면 deploy.sh가 이미지와 함께 이 커밋의 설정으로 되돌린다.
previous=""
if [ "$synced" -eq 1 ]; then
    previous=$original
    if [ -n "$running" ] && git cat-file -e "$running:ops/sync-repo.sh" 2> /dev/null; then previous=$running; fi
fi
neighbors_ok=1
if ! neighbors_before=$(neighbor_snapshot); then
    neighbors_ok=0
    echo "컨테이너 목록을 읽지 못해서 이웃 컨테이너 비교를 건너뛴다" >&2
fi
PREVIOUS_COMMIT=$previous ops/deploy.sh "$tag"
code=$?
# 이웃이 바뀌었으면 알리되 롤백하지 않는다. 우리 탓인지 알 수 없고 우리를 되돌려도 이웃이 낫지 않는다.
if [ "$neighbors_ok" -eq 1 ] && ! compare_neighbors "$neighbors_before" && [ "$code" -eq 0 ]; then
    code=13
fi
if [ "$code" -eq 10 ] && [ "$synced" -eq 1 ]; then
    restore_original
fi
exit "$code"
