#!/bin/sh
# nginx가 읽을 서버 인증서 두 파일(fullchain.pem, privkey.pem)이 쓸 만한지 점검한다. 컨테이너 안에서 돌린다(issue-cert.sh가 운영 발급 직후 부른다).
# 사전 점검(preflight.sh)은 서버에 아무것도 만들지 않는 규칙이라 Docker 볼륨 안을 읽을 수 없어서 따로 둔다. 키 내용은 출력하지 않는다.
# 환경변수: CERTS_DIR(기본 /certs), MIN_DAYS(기본 14, 만료 임박 알림과 같은 기준), TLS_DOMAIN(주면 인증서의 이름에 있는지도 본다)
# 종료 코드: 0 모두 통과, 1 하나라도 실패
set -u

certs=${CERTS_DIR:-/certs}
min_days=${MIN_DAYS:-14}
domain=${TLS_DOMAIN:-}
failures=0

ok() { echo "OK   $1"; }
fail() {
    echo "FAIL $1" >&2
    failures=$((failures + 1))
}

for name in fullchain.pem privkey.pem; do
    if [ -s "$certs/$name" ]; then
        ok "$name 있음"
    else
        fail "$certs/$name 이 없거나 비어 있다"
    fi
done
# 이후 검사는 두 파일이 있어야 의미가 있다.
[ "$failures" -eq 0 ] || exit 1

if ! openssl x509 -in "$certs/fullchain.pem" -noout 2> /dev/null; then
    fail "fullchain.pem이 인증서가 아니다"
    exit 1
fi

# 만료 임박 알림(14일 미만)과 같은 기준으로 본다. 더 적게 남은 인증서를 배포하면 곧바로 알림이 울린다.
if openssl x509 -in "$certs/fullchain.pem" -noout -checkend $((min_days * 86400)) > /dev/null; then
    ok "만료까지 ${min_days}일 넘게 남았다"
else
    fail "만료까지 ${min_days}일 이하로 남았거나 이미 만료됐다"
fi

# 인증서와 키가 한 쌍인지 공개키로 비교한다. 둘 중 하나라도 못 읽으면 빈 값끼리 같아 보이지 않게 따로 막는다.
cert_public=$(openssl x509 -in "$certs/fullchain.pem" -noout -pubkey 2> /dev/null | sha256sum | cut -d' ' -f1)
key_public_raw=$(openssl pkey -in "$certs/privkey.pem" -pubout 2> /dev/null)
if [ -z "$key_public_raw" ]; then
    fail "privkey.pem을 키로 읽지 못했다"
elif [ "$(printf '%s\n' "$key_public_raw" | sha256sum | cut -d' ' -f1)" = "$cert_public" ]; then
    ok "인증서와 키가 한 쌍이다"
else
    fail "인증서와 키가 한 쌍이 아니다(짝이 맞지 않는다)"
fi

if [ -n "$domain" ]; then
    # 이름 목록을 한 줄씩 나눠 통째로 같은 것만 인정한다. api.example.com.evil.test 같은 이름을 맞는 것으로 보지 않는다.
    if openssl x509 -in "$certs/fullchain.pem" -noout -ext subjectAltName 2> /dev/null \
        | tr ',' '\n' | sed -n 's/^ *DNS://p' | grep -Fxq "$domain"; then
        ok "인증서에 ${domain} 이름이 있다"
    else
        fail "인증서에 ${domain} 이름이 없다"
    fi
fi

[ "$failures" -eq 0 ]
