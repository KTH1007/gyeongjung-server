#!/usr/bin/env bash
# 서버 저장소의 파일(ops/, compose)을 배포할 커밋으로 맞춘다(#61). 이미지와 설정이 다른 커밋에서 오지 않게 main의 최신이 아니라 그 커밋을 받는다.
# main에 있는 커밋만 받는다. 배포 키가 유출돼도 머지되지 않은 코드를 서버에 놓을 수 없다. .env처럼 git이 모르는 파일은 건드리지 않는다.
# 사용법: ops/sync-repo.sh <커밋>
# 종료 코드: 0 맞춤(이미 그 커밋인 경우 포함), 1 맞추지 못함(파일은 그대로), 2 입력 오류,
#            3 이 스크립트가 없던 옛 커밋(파일은 그대로. 되돌리면 다음 배포가 파일을 맞추지 못한다),
#            5 바꾸다 실패했고 되돌리지도 못함(파일이 일부만 바뀌었을 수 있다. 사람이 봐야 한다)
set -uo pipefail
# 강제 명령(ssh-deploy.sh)의 umask 077을 물려받으면 파일이 600으로 생겨서 다른 사용자로 도는 컨테이너가 마운트한 설정을 못 읽는다.
umask 022

cd "$(dirname "$0")/.." || exit 1

commit=${1:-}
if ! [[ $commit =~ ^[0-9a-f]{7,40}$ ]]; then
    echo "커밋은 소문자 16진수 7~40자여야 한다: '${commit}'" >&2
    exit 2
fi

full_hash() { git rev-parse --verify --quiet "$commit^{commit}"; }

# 이미 아는 커밋이면 받지 않는다. GitHub에 닿지 못해도 이전 버전으로 되돌릴 수 있어야 한다.
if ! full=$(full_hash); then
    if ! GIT_TERMINAL_PROMPT=0 git -c http.lowSpeedLimit=1000 -c http.lowSpeedTime=30 \
        fetch --quiet origin refs/heads/main:refs/remotes/origin/main; then
        echo "GitHub에서 main을 받지 못했다" >&2
        exit 1
    fi
    if ! full=$(full_hash); then
        echo "main에 없는 커밋이다: $commit" >&2
        exit 1
    fi
fi
if ! git merge-base --is-ancestor "$full" refs/remotes/origin/main; then
    echo "main에 머지되지 않은 커밋이다: $commit" >&2
    exit 1
fi
# 서버에서 손으로 고친 파일이 있으면 덮어쓰지 않는다. 어느 쪽이 맞는지는 사람이 정한다.
if ! changed=$(git status --porcelain --untracked-files=no); then
    echo "서버 저장소의 상태를 읽지 못했다" >&2
    exit 1
fi
if [ -n "$changed" ]; then
    printf '서버에서 고친 파일이 있어서 맞추지 않는다:\n%s\n' "$changed" >&2
    exit 1
fi

if ! git cat-file -e "$full:ops/sync-repo.sh" 2> /dev/null; then
    echo "자동 갱신이 생기기 전의 커밋이라 서버 파일은 그대로 둔다: $commit"
    exit 3
fi

before=$(git rev-parse HEAD) || exit 1
if ! git checkout --quiet -B main "$full"; then
    # checkout은 실패해도 파일 일부를 바꿨을 수 있다. 시작할 때 깨끗했으므로 원래 커밋으로 되돌리면 된다.
    echo "서버 파일을 $commit(으)로 바꾸지 못했다. 원래 커밋으로 되돌린다: $before" >&2
    if git reset --quiet --hard "$before"; then
        exit 1
    fi
    echo "원래 커밋으로 되돌리지도 못했다. 서버 파일이 일부만 바뀌었을 수 있다(git status로 본다)" >&2
    exit 5
fi
echo "서버 파일: $full"
