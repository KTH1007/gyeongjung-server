#!/usr/bin/env bash
# nginx 시험용 Authenticated Origin Pulls(#39) 인증서 두 벌을 만든다. 사용: make-test-aop.sh <시험 인증서 폴더>
# <폴더>/aop: 시험 nginx가 믿는 CA(ca.pem)와 그 CA가 서명한 클라이언트 인증서(client.pem, client.key).
# <폴더>/aop-other: 다른 CA가 만든 한 벌(nginx가 거절해야 하는 인증서).
# 시험용이라 유효 기간이 짧고(클라이언트 10일, CA 20일) 폴더는 저장소에 올리지 않는다.
set -euo pipefail

dir=${1:?사용: make-test-aop.sh <시험 인증서 폴더>}
here=$(dirname "$0")

# 만들기 스크립트는 내용이 있는 폴더에 덮어쓰지 않으므로 지난 시험의 것을 먼저 지운다.
rm -rf "$dir/aop" "$dir/aop-other"
mkdir -p "$dir"
for name in aop aop-other; do
    bash "$here/../../tls/make-origin-pull-cert.sh" "$dir/$name" 10 20 > /dev/null
done
