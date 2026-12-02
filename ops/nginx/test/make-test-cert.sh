#!/usr/bin/env bash
# nginx TLS 시험용 자체 서명 인증서를 만든다. 사용: make-test-cert.sh <폴더> [이름]
# 운영 인증서가 아니다. 이름은 시험용 도메인이고 유효 기간은 2일이다. 호스트에 openssl 3이 필요하다.
set -euo pipefail

dir=${1:?사용: make-test-cert.sh <폴더> [이름]}
name=${2:-api.gyeongjung.test}

mkdir -p "$dir"
openssl req -x509 -newkey rsa:2048 -nodes -days 2 \
    -subj "/CN=${name}" -addext "subjectAltName=DNS:${name}" \
    -keyout "$dir/privkey.pem" -out "$dir/fullchain.pem" 2> /dev/null
chmod 644 "$dir/fullchain.pem"
chmod 600 "$dir/privkey.pem"
