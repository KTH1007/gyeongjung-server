#!/usr/bin/env bash
# Authenticated Origin Pulls에 쓰는 CA와 클라이언트 인증서를 만든다(#39).
# Cloudflare가 우리 서버(nginx)에 접속할 때 이 클라이언트 인증서를 내밀고, nginx는 이 CA가 서명한 것만 받는다(ssl_verify_client).
# 사용: make-origin-pull-cert.sh <출력 폴더> [클라이언트 인증서 유효 일수(기본 730)] [CA 유효 일수(기본 3650)]
# 만드는 것: ca.pem(공개. 저장소에 올리고 nginx가 믿는다), client.pem(공개. Cloudflare에 올린다), ca.key와 client.key(개인 키).
# 개인 키는 저장소와 채팅에 두지 않는다. client.key는 Cloudflare에 올린 뒤 지우거나 저장소 밖에서만 보관하고, ca.key는 클라이언트
# 인증서를 다시 발급할 때만 필요하다. 클라이언트 인증서가 만료되면 Cloudflare에서 nginx로 가는 모든 요청이 거절되므로 만료일을 기록한다.
# 클라이언트 인증서의 기본 유효 기간은 2년이다(Cloudflare 문서의 예시와 같다). 만료되면 Cloudflare에서 nginx로 가는 요청이 모두 거절되므로
# 너무 짧게 잡지 않지만, 길수록 키가 유출됐을 때의 노출 기간이 길어진다. 만료 30일 전과 14일 전에 오는 Cloudflare 알림(설정 필요)과
# 서버 접근 로그의 남은 일수(cvr)로 만료를 놓치지 않는다.
# 호스트에 openssl이 필요하다. OpenSSL 3으로 시험했고, macOS 기본 LibreSSL 3.3.6에서도 같은 인증서가 만들어졌다(2026-12-07, OpenSSL 3으로
# 확장과 검증을 확인).
# 종료 코드: 0 성공, 2 입력 오류(인자, 이미 내용이 있는 폴더)
set -euo pipefail

usage() {
    echo "사용: make-origin-pull-cert.sh <출력 폴더> [클라이언트 유효 일수] [CA 유효 일수]" >&2
    exit 2
}
[ $# -ge 1 ] && [ $# -le 3 ] || usage
dir=$1
# 인자가 아예 없을 때만 기본값을 쓴다. 빈 값("$DAYS"가 비어 있는 호출 등)은 실수이므로 아래 검사에서 거절한다.
client_days=${2-730}
ca_days=${3-3650}

for days in "$client_days" "$ca_days"; do
    [[ $days =~ ^[1-9][0-9]*$ ]] || { echo "일수는 1 이상의 정수여야 한다: '$days'" >&2; exit 2; }
done
# CA가 먼저 만료되면 그 아래 클라이언트 인증서도 못 쓴다.
[ "$ca_days" -gt "$client_days" ] || { echo "CA 유효 일수($ca_days)는 클라이언트($client_days)보다 길어야 한다" >&2; exit 2; }
# 기존 키를 덮어쓰면 이미 Cloudflare에 올린 인증서와 짝이 어긋난다. 목록을 읽지 못하는 폴더(읽기 권한 없음)도 비어 있다고 보지 않는다.
if [ -e "$dir" ]; then
    listing=$(ls -A "$dir" 2> /dev/null) || { echo "폴더의 목록을 읽을 수 없다: $dir" >&2; exit 2; }
    [ -z "$listing" ] || { echo "비어 있지 않은 폴더에는 만들지 않는다: $dir" >&2; exit 2; }
fi

# 새로 만드는 파일은 소유자만 읽는다. 공개 인증서만 아래에서 풀어 준다.
umask 077
mkdir -p "$dir"
chmod 700 "$dir"
# 중간에 실패하면 반쯤 만든 개인 키가 남지 않게 폴더를 지운다(위에서 비어 있거나 없던 폴더만 여기까지 온다).
trap 'rm -rf "$dir"' ERR

openssl req -x509 -newkey rsa:3072 -nodes -days "$ca_days" \
    -subj "/CN=gyeongjung origin-pull CA" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
    -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -keyout "$dir/ca.key" -out "$dir/ca.pem" 2> /dev/null

openssl req -newkey rsa:2048 -nodes -subj "/CN=gyeongjung cloudflare origin pull" \
    -keyout "$dir/client.key" -out "$dir/client.csr" 2> /dev/null
# 클라이언트 인증에만 쓸 수 있고 CA가 될 수 없다. 서버 인증에도 통하는 인증서가 새면 원본 서버를 사칭할 수 있다.
printf '%s\n' "basicConstraints=critical,CA:FALSE" "keyUsage=critical,digitalSignature" \
    "extendedKeyUsage=clientAuth" > "$dir/client.ext"
openssl x509 -req -in "$dir/client.csr" -CA "$dir/ca.pem" -CAkey "$dir/ca.key" -CAcreateserial \
    -days "$client_days" -extfile "$dir/client.ext" -out "$dir/client.pem" 2> /dev/null

rm -f "$dir/client.csr" "$dir/client.ext" "$dir/ca.srl"
chmod 644 "$dir/ca.pem" "$dir/client.pem"

fingerprint() { openssl x509 -in "$1" -noout -fingerprint -sha256 | cut -d= -f2; }
expiry() { openssl x509 -in "$1" -noout -enddate | cut -d= -f2; }
echo "CA 인증서: $dir/ca.pem"
echo "  SHA256 지문: $(fingerprint "$dir/ca.pem")"
echo "  만료: $(expiry "$dir/ca.pem")"
echo "클라이언트 인증서: $dir/client.pem"
echo "  SHA256 지문: $(fingerprint "$dir/client.pem")"
echo "  만료: $(expiry "$dir/client.pem")"
echo "개인 키($dir/ca.key, $dir/client.key)는 이 폴더 밖과 저장소에 복사하지 않는다."
