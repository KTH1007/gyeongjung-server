#!/usr/bin/env bash
# 서버 저장소의 파일을 배포할 커밋으로 맞추고(ops/sync-repo.sh) 그 커밋의 ops/deploy.sh로 배포한다(#61). 배포 락 안에서 돈다.
# 사용법: IMAGE_REGISTRY=ghcr.io/<소유자> ops/release.sh deploy|auto <태그>
#   deploy  사람이 누른 배포와 롤백. 항상 배포한다
#   auto    머지 뒤의 자동 배포. 도는 버전과 비교해 문서와 시험만 바뀌었거나 더 새롭지 않으면 배포하지 않는다
# 종료 코드: 4 배포할 변경이 없음(auto), 10 배포 전 단계 실패(서버 파일도 원래대로), 12 사전 점검이 막음(auto, 서버 파일도 원래대로),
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
PREVIOUS_COMMIT=$previous ops/deploy.sh "$tag"
code=$?
if [ "$code" -eq 10 ] && [ "$synced" -eq 1 ]; then
    restore_original
fi
exit "$code"
