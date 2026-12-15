#!/usr/bin/env bash
# 자동 배포를 할지 정한다(#61). deploy 워크플로의 gate 잡이 부르고, 결과를 GITHUB_OUTPUT에 deploy=true|false로 쓴다.
# 저장소 변수 AUTO_DEPLOY는 표현식으로 비교하지 않는다. 표현식의 문자열 비교는 대소문자를 가리지 않아 TRUE도 통과한다.
# main의 끝 커밋만 배포한다. 옛 커밋의 CI를 다시 돌리거나 CI가 도는 사이 다른 PR이 머지되면, 더 새 커밋의 배포가 뒤따르므로
# 이 실행은 비켜선다(옛 커밋의 배포가 새 커밋의 대기 중인 배포를 밀어내지 않게).
# 환경변수: AUTO_DEPLOY, HEAD_SHA(CI가 통과한 커밋), REPOSITORY(소유자/이름), GITHUB_OUTPUT, GH_TOKEN(gh가 쓴다)
# 종료 코드: 0 정함(배포 여부는 출력), 1 main의 끝 커밋을 알지 못함(배포하지 않음)
set -uo pipefail

decide() { # true|false, 이유
    echo "deploy=$1" >> "$GITHUB_OUTPUT"
    echo "자동 배포: $1 ($2)"
}

if [ "${AUTO_DEPLOY:-}" != true ]; then
    decide false "저장소 변수 AUTO_DEPLOY가 true가 아니다"
    exit 0
fi

if ! main=$(gh api "repos/$REPOSITORY/commits/main" --jq .sha) || ! [[ $main =~ ^[0-9a-f]{40}$ ]]; then
    echo "main의 끝 커밋을 알지 못했다" >&2
    decide false "main의 끝 커밋을 알지 못했다"
    exit 1
fi

if [ "$main" != "$HEAD_SHA" ]; then
    decide false "main의 끝 커밋이 아니다: $HEAD_SHA (지금 main $main). 끝 커밋의 배포가 뒤따른다"
    exit 0
fi
decide true "main의 끝 커밋 $HEAD_SHA"
