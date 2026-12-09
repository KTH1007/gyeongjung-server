#!/usr/bin/env bash
# 서비스가 마운트하는 설정 파일의 내용 해시를 출력한다(#63).
# 파일 하나를 마운트한 컨테이너는 git이 파일을 바꿔치기해도 옛 내용을 보고, 폴더를 마운트한 Grafana도 시작 때만 읽는다. 그래서
# compose 파일이 이 해시를 서비스 라벨로 달아서, 설정 파일 내용이 바뀐 서비스는 다음 `up -d`에서 다시 만들어지게 한다.
# 사용법: ops/config-hash.sh <서비스>   해시 한 줄
#         ops/config-hash.sh --env      모든 서비스의 CONFIG_HASH_<서비스>=<해시> 줄(서비스 이름의 -는 _로, 대문자)
# 종료 코드: 0 성공, 2 입력 오류(알 수 없는 서비스, 마운트할 경로가 없음)
set -uo pipefail

cd "$(dirname "$0")/.." || exit 1

# 서비스가 docker-compose*.yml에서 ./ops 아래로 마운트하는 경로들이다. compose 파일과 같아야 하고, 시험(ConfigHashScriptTest)이
# compose의 마운트를 읽어서 여기서 빠진 것이 없는지 확인한다. certbot은 요청 때마다 새로 만들어 실행하고 끝나서 해시를 달지 않는다.
services="prometheus grafana nginx backup certbot-renew blackbox slowlog-rotate"
paths_of() {
    case $1 in
        prometheus) echo ops/prometheus/prometheus.yml ;;
        grafana) echo ops/grafana/provisioning/datasources ops/grafana/provisioning/dashboards ops/grafana/dashboards ops/grafana/alerting ;;
        nginx) echo ops/nginx/nginx.conf ops/nginx/templates ops/nginx/errors ops/nginx/docker-entrypoint.d/40-reload-on-cert-change.sh ops/nginx/origin-pull-ca.pem ;;
        backup) echo ops/backup ;;
        certbot-renew) echo ops/tls/deploy-hook.sh ops/tls/renew-loop.sh ;;
        blackbox) echo ops/prometheus/blackbox.yml ;;
        slowlog-rotate) echo ops/mysql ;;
        *) return 1 ;;
    esac
}

# 맥에는 sha256sum이 없다.
sha256() {
    if command -v sha256sum > /dev/null 2>&1; then sha256sum; else shasum -a 256; fi
}

hash_of() { # 서비스 이름
    local paths path file files digest listing
    if ! paths=$(paths_of "$1"); then
        echo "알 수 없는 서비스다: '$1'" >&2
        return 2
    fi
    # 없는 경로를 빼고 해시를 내면 파일이 지워진 배포가 "바뀌지 않음"으로 보이고, compose는 없는 마운트 원본을 폴더로 만들어 버린다.
    for path in $paths; do
        if [ ! -e "$path" ]; then
            echo "마운트할 경로가 없다: $path ($1)" >&2
            return 2
        fi
    done
    # 파일 이름과 내용을 함께 해시에 넣는다(파일이 지워지거나 이름이 바뀌어도 바뀌게). 정렬해서 찾는 순서에 기대지 않는다.
    # 경로에 공백이 없어서 따옴표 없이 풀어서 넘긴다.
    # shellcheck disable=SC2086
    if ! files=$(find $paths -type f | LC_ALL=C sort); then
        echo "파일 목록을 읽지 못했다 ($1)" >&2
        return 2
    fi
    # 파이프 안의 반복문은 중간 파일의 실패를 마지막 반복의 성공으로 덮어서, 읽지 못한 파일을 뺀 해시를 성공으로 내보낸다.
    # 그러면 그 파일의 내용만 바뀐 배포가 재생성을 놓치므로 반복마다 실패를 직접 보고 멈춘다.
    listing=""
    while IFS= read -r file; do
        [ -n "$file" ] || continue
        if ! digest=$(sha256 < "$file"); then
            echo "파일을 읽지 못했다: $file ($1)" >&2
            return 2
        fi
        listing="$listing$file $digest"$'\n'
    done <<< "$files"
    printf '%s' "$listing" | sha256 | cut -d' ' -f1
}

if [ "${1:-}" = --env ]; then
    for service in $services; do
        value=$(hash_of "$service") || exit 2
        echo "CONFIG_HASH_$(echo "$service" | tr 'a-z-' 'A-Z_')=$value"
    done
    exit 0
fi
hash_of "${1:-}"
