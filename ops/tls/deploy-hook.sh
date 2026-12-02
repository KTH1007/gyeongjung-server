#!/bin/sh
# certbot이 인증서를 발급하거나 갱신한 뒤 컨테이너 안에서 돌리는 훅(--deploy-hook)이다.
# RENEWED_LINEAGE(certbot이 정한다)의 인증서와 키를, nginx가 읽는 볼륨(CERTS_DIR, 기본 /certs)에 평평한 파일 두 개로 복사한다.
# certbot의 live 폴더는 archive를 가리키는 링크라서 폴더째 마운트하면 링크가 끊긴다. nginx를 재로드하지는 않는다.
set -eu

lineage=${RENEWED_LINEAGE:-}
certs=${CERTS_DIR:-/certs}

if [ -z "$lineage" ]; then
    echo "RENEWED_LINEAGE가 없다. certbot이 발급 뒤에 부르는 훅이다" >&2
    exit 1
fi

# 스테이징 인증서는 브라우저와 Cloudflare가 믿지 않는다. nginx가 내주면 Full (strict)가 연결을 거절한다.
case $(basename "$lineage") in
    *-staging)
        echo "스테이징 인증서라서 nginx 볼륨에 넣지 않는다: $lineage"
        exit 0
        ;;
esac

# 복사를 시작하기 전에 모두 확인한다. 인증서만 새 것으로 바뀌고 키가 옛것이면 둘이 짝이 안 맞는다.
for name in fullchain.pem privkey.pem; do
    if [ ! -s "$lineage/$name" ]; then
        echo "$lineage/$name 이 없거나 비어 있다" >&2
        exit 1
    fi
done
if [ ! -d "$certs" ]; then
    echo "인증서 볼륨이 없다: $certs" >&2
    exit 1
fi

# 같은 폴더에 임시 파일을 만들어 이름을 바꾸는 방식이라 nginx가 쓰다 만 파일을 읽지 않는다.
umask 077
chain_tmp=$(mktemp "$certs/.fullchain.XXXXXX")
key_tmp=$(mktemp "$certs/.privkey.XXXXXX")
trap 'rm -f "$chain_tmp" "$key_tmp"' EXIT
cp "$lineage/fullchain.pem" "$chain_tmp"
cp "$lineage/privkey.pem" "$key_tmp"
chmod 644 "$chain_tmp"
chmod 600 "$key_tmp"
mv "$chain_tmp" "$certs/fullchain.pem"
mv "$key_tmp" "$certs/privkey.pem"
echo "인증서를 볼륨에 넣었다: $certs (nginx 재로드는 따로 한다)"
