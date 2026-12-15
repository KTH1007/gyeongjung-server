#!/usr/bin/env bash
# CI 러너가 서버에 SSH로 접속해서 사전 점검과 배포를 차례로 실행한다. 서버 쪽은 강제 명령(ops/ssh-deploy.sh)이 이 둘만 허용한다.
# 사용법: DEPLOY_HOST=... DEPLOY_USER=... DEPLOY_SSH_KEY_FILE=... DEPLOY_KNOWN_HOSTS_FILE=... ops/remote-deploy.sh <태그>
# 배포 뒤에 사전 점검을 한 번 더 해서 배포가 이웃 서비스나 서버 자원을 망가뜨리지 않았는지 본다.
# 환경변수: DEPLOY_PORT(기본 22), DEPLOY_SKIP_PREFLIGHT(정확히 1이면 앞뒤 점검을 건너뜀. 점검이 막는 상황의 비상 롤백용),
#           DEPLOY_AUTO(정확히 1이면 자동 배포로 요청. 서버가 바뀐 것이 없다고 보면 배포하지 않는다),
#           DEPLOY_SSH_BIN(시험용 ssh 대체)
# 호스트 키는 미리 받아 둔 파일(DEPLOY_KNOWN_HOSTS_FILE)로 고정한다. 처음 보는 호스트를 믿지 않는다(중간자 공격 방지).
# 비밀(키 파일 내용)은 읽거나 출력하지 않고 경로만 ssh에 넘긴다. set -x를 쓰지 않는다.
# 종료 코드: 2 입력 오류, 12 사전 점검 실패(배포를 시작하지 않음), 그 외에는 배포의 종료 코드를 그대로
#           (4 배포할 변경이 없음, 10 배포 전 단계 실패, 11 다른 배포 진행 중, 20 롤백됨, 30 수동 조치 필요, 126 서버가 명령을 거부,
#            255 SSH 연결 실패). 13은 배포는 됐지만 배포 뒤 점검이 실패한 것이다
set -uo pipefail

tag=${1:-}
host=${DEPLOY_HOST:-}
user=${DEPLOY_USER:-}
key=${DEPLOY_SSH_KEY_FILE:-}
known=${DEPLOY_KNOWN_HOSTS_FILE:-}
port=${DEPLOY_PORT:-22}
ssh_bin=${DEPLOY_SSH_BIN:-ssh}

if ! [[ $tag =~ ^[0-9a-f]{7,40}$ ]]; then
    echo "태그는 소문자 16진수 7~40자(커밋 해시)여야 한다: '${tag}'" >&2
    exit 2
fi
if ! [[ $host =~ ^[A-Za-z0-9][A-Za-z0-9.-]*$ ]]; then
    echo "DEPLOY_HOST가 올바르지 않다" >&2
    exit 2
fi
if ! [[ $user =~ ^[a-z_][a-z0-9_-]*$ ]]; then
    echo "DEPLOY_USER가 올바르지 않다" >&2
    exit 2
fi
if ! [[ $port =~ ^[0-9]+$ ]] || [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then
    echo "DEPLOY_PORT는 1~65535 숫자여야 한다" >&2
    exit 2
fi
if [ ! -f "$key" ]; then
    echo "DEPLOY_SSH_KEY_FILE이 가리키는 파일이 없다" >&2
    exit 2
fi
if [ ! -f "$known" ]; then
    echo "DEPLOY_KNOWN_HOSTS_FILE이 가리키는 파일이 없다. 호스트 키를 고정하지 않고는 접속하지 않는다" >&2
    exit 2
fi

ssh_options=(-i "$key" -p "$port" -o IdentitiesOnly=yes -o BatchMode=yes -o StrictHostKeyChecking=yes
    -o "UserKnownHostsFile=$known" -o ConnectTimeout=20 -o ServerAliveInterval=30 -o ServerAliveCountMax=10)

# 원격 명령은 항상 한 문자열로 넘긴다. 서버의 강제 명령이 정규식으로 다시 검사한다.
remote() { "$ssh_bin" "${ssh_options[@]}" "$user@$host" "$1"; }

mode=deploy
[ "${DEPLOY_AUTO:-}" = 1 ] && mode=auto

# 자동 배포는 서버가 배포할 변경인지 먼저 정한 뒤 락 안에서 사전 점검을 한다. 여기서 먼저 하면 문서만 바뀐 머지도
# 이웃 서비스 이상 같은 이유로 막혀 실패 알림이 간다.
if [ "$mode" = auto ]; then
    echo "사전 점검은 서버가 배포하기로 정한 뒤에 한다(자동 배포)"
elif [ "${DEPLOY_SKIP_PREFLIGHT:-}" = 1 ]; then
    echo "사전 점검을 건너뛴다 (DEPLOY_SKIP_PREFLIGHT=1)"
else
    echo "사전 점검: $tag"
    remote "preflight $tag"
    code=$?
    if [ "$code" -eq 255 ]; then
        echo "SSH 연결에 실패했다. 호스트, 포트, 키, 고정한 호스트 키(known_hosts)를 확인한다" >&2
        exit 255
    fi
    if [ "$code" -ne 0 ]; then
        echo "사전 점검에서 막혀서 배포를 시작하지 않는다 (서버는 바뀌지 않았다)" >&2
        exit 12
    fi
fi

echo "배포($mode): $tag"
remote "$mode $tag"
code=$?
case $code in
    0) echo "배포 성공" ;;
    4) echo "배포할 변경이 없다(문서와 시험만 바뀌었거나 이미 배포된 버전). 서버는 그대로다" ;;
    10) echo "배포 전 단계에서 멈췄다. 아무것도 바꾸지 않았다" >&2 ;;
    11) echo "다른 배포가 진행 중이다. 끝난 뒤에 다시 실행한다" >&2 ;;
    20) echo "새 버전이 확인을 통과하지 못해서 이전 버전으로 되돌렸다. 이번 배포는 실패다" >&2 ;;
    30) echo "되돌림까지 실패했거나 되돌릴 이전 버전이 없다. 수동 조치가 필요하다 (docs/runbook.md)" >&2 ;;
    126) echo "서버가 이 명령을 받아들이지 않는다(허용되지 않은 명령). authorized_keys의 강제 명령 설정을 확인한다" >&2 ;;
    12) echo "사전 점검에서 막혀서 배포하지 않았다 (서버는 바뀌지 않았다)" >&2 ;;
    13) echo "배포는 됐지만 이웃 컨테이너가 배포 전과 다르다. 서버의 ~/.gyeongjung/neighbors-*.txt를 본다 (docs/runbook.md)" >&2 ;;
    255) echo "SSH 연결에 실패했거나 도중에 끊겼다. 배포는 서버에서 끝까지 갔을 수 있으니 서버의 deploy.log와 도는 이미지 태그를 확인한다" >&2 ;;
    *) echo "배포가 종료 코드 ${code}로 끝났다" >&2 ;;
esac

# 컨테이너를 바꿨다면(성공이나 롤백) 같은 서버의 다른 서비스와 자원이 멀쩡한지 다시 본다.
if { [ "$code" -eq 0 ] || [ "$code" -eq 13 ] || [ "$code" -eq 20 ]; } && [ "${DEPLOY_SKIP_PREFLIGHT:-}" != 1 ]; then
    echo "배포 뒤 점검"
    if ! remote "preflight"; then
        echo "배포 뒤 점검이 실패했다. 이웃 서비스와 서버 자원을 지금 확인한다" >&2
        [ "$code" -eq 0 ] && code=13
    fi
fi
exit "$code"
