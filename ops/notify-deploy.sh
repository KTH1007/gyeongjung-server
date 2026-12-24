#!/usr/bin/env bash
# 배포 결과를 디스코드로 알린다(#61). 배포 워크플로의 마지막 잡이 부른다. 자동 배포는 사람이 지켜보지 않으므로 결과를 따로 알린다.
# 환경변수: DISCORD_WEBHOOK_URL(없으면 보내지 않음), DEPLOY_CODE(ops/remote-deploy.sh의 종료 코드, 비면 배포 단계까지 가지 못함),
#           DEPLOY_RESULT(배포 잡의 결과), TAG(배포한 커밋), RUN_URL(워크플로 실행 주소)
# 종료 코드: 0 보냄 또는 보낼 것이 없음, 1 보내지 못함
set -uo pipefail

code=${DEPLOY_CODE:-}
tag=${TAG:-}
# 배포 잡이 시간 초과나 러너 문제로 끊기면 종료 코드를 남기지 못한다. 서버는 교체 중일 수 있어서 결과를 모른다고 알린다.
if [ -z "$code" ] && [ "${DEPLOY_RESULT:-skipped}" != skipped ]; then code=255; fi
case $code in
    4) echo "배포할 변경이 없어서 알리지 않는다"; exit 0 ;;
    0) message="배포 성공" ;;
    10 | 12) message="배포하지 않았다. 서버는 바뀌지 않았다. 다음 배포 전에 원인을 본다" ;;
    11) message="다른 배포가 진행 중이라 이번 배포는 건너뛰었다. 서버는 바뀌지 않았다" ;;
    13) message="배포는 됐지만 배포 뒤 점검(이웃 컨테이너, 이웃 서비스, 메모리, 디스크)이 실패했다. 지금 확인해야 한다" ;;
    20) message="새 버전이 확인을 통과하지 못해서 이전 버전으로 되돌렸다. 서비스는 이전 버전으로 돈다" ;;
    30) message="되돌림까지 실패했다. 서비스가 멈췄을 수 있어서 지금 확인해야 한다 (docs/runbook.md)" ;;
    126) message="서버가 배포 명령을 거부했다(강제 명령 설정). 서버는 바뀌지 않았다" ;;
    255) message="배포 결과를 확인하지 못했다(SSH 실패나 끊김). 배포는 서버에서 끝까지 갔을 수 있으니 deploy.log와 도는 이미지 태그를 확인한다" ;;
    "") message="자동 배포 판단이나 이미지 빌드, 배포 준비에서 실패했다. 서버는 바뀌지 않았다" ;;
    *) message="배포가 종료 코드 ${code}로 끝났다. 지금 확인해야 한다" ;;
esac

if [ -z "${DISCORD_WEBHOOK_URL:-}" ]; then
    echo "웹훅이 없어서 알리지 않는다: $message"
    exit 0
fi

# 웹훅 주소는 비밀이라 명령 인자(프로세스 목록에 보인다)로 넘기지 않고 권한 600 파일로 넘긴다.
umask 077
config=$(mktemp) || exit 1
trap 'rm -f "$config"' EXIT
printf 'url = "%s"\n' "$DISCORD_WEBHOOK_URL" > "$config"

# 본문의 따옴표와 줄바꿈을 직접 이스케이프하지 않으려고 JSON은 python으로 만든다. 멘션은 막는다.
body=$(python3 -c 'import json,sys; print(json.dumps({"content": sys.argv[1], "allowed_mentions": {"parse": []}}, ensure_ascii=False))' \
    "[배포] ${message}
커밋 ${tag:0:7}
${RUN_URL:-}") || exit 1

if ! printf '%s' "$body" | curl -fsS -m 15 -K "$config" -H 'Content-Type: application/json' --data-binary @- > /dev/null; then
    echo "디스코드로 알리지 못했다: $message" >&2
    exit 1
fi
echo "알렸다: $message"
