#!/bin/sh
# nginx 컨테이너가 시작될 때 공식 이미지의 entrypoint가 한 번 실행한다(/docker-entrypoint.d/). 인증서나 키 파일의 내용이 바뀌면
# nginx를 재로드하는 감시 루프를 백그라운드로 띄운다. 갱신 컨테이너는 파일만 쓰고 재로드는 nginx가 스스로 해서,
# 컨테이너끼리 프로세스나 Docker 소켓을 공유하지 않는다. 확인 주기는 CERT_RELOAD_INTERVAL(초, 기본 600)이다.
set -eu

certs=/etc/nginx/certs
interval=${CERT_RELOAD_INTERVAL:-600}

# 파일 이름이나 수정 시각이 아니라 내용으로 비교한다. 갱신이 임시 파일을 이름 바꾸기로 넣어도 같은 내용을 다시 써도 틀리지 않는다.
# 키도 서명에 넣는다. 정상적인 갱신은 인증서가 항상 바뀌어서 인증서만으로도 충분하다(키를 빼도 시험이 통과한다). 키만 바뀌는 드문 경우를
# 놓치는 쪽의 피해가 더 커서, 읽기 한 번을 더 쓰는 것으로 막아 둔다.
signature() { cat "$certs/fullchain.pem" "$certs/privkey.pem" 2> /dev/null | sha256sum | cut -d' ' -f1; }

watch() {
    last=$(signature)
    warned=""
    while true; do
        sleep "$interval"
        now=$(signature)
        [ "$now" = "$last" ] && continue
        # 인증서와 키가 서로 맞지 않거나 파일이 비는 중간 상태에서는 재로드하지 않고 기존 인증서로 계속 응답한다.
        # 다음 확인에서 다시 보고, 같은 상태에서는 경고를 한 번만 남긴다.
        if ! nginx -t > /dev/null 2>&1; then
            if [ "$now" != "$warned" ]; then
                echo "인증서 파일이 바뀌었지만 nginx -t가 실패해 재로드하지 않는다. 기존 인증서를 계속 쓴다" >&2
                warned=$now
            fi
            continue
        fi
        if nginx -s reload; then
            last=$now
            echo "인증서 파일이 바뀌어 nginx를 재로드했다"
        fi
    done
}

watch &
