#!/usr/bin/env bash
# Let's Encrypt 서버 인증서를 DNS 검증으로 발급한다. Cloudflare DNS에 TXT 레코드를 잠깐 만들었다 지운다. 서버에서 사람이 한 번 돌린다.
# 사용법: TLS_DOMAIN=<이름> TLS_EMAIL=<이메일> CLOUDFLARE_CREDENTIALS_FILE=<토큰 파일의 절대 경로> ops/tls/issue-cert.sh staging|production
#   staging    시험용 서버로 발급한다. 이 인증서는 브라우저와 Cloudflare가 믿지 않아서 nginx 볼륨에 넣지 않는다. 먼저 이것으로 확인한다.
#   production 진짜 발급이다. 도메인 이름이 공개 인증서 투명성 로그에 영구히 남고, 같은 이름은 7일에 5번까지만 발급된다.
# 토큰 파일: `dns_cloudflare_api_token = <토큰>` 한 줄. 이 존의 DNS 편집 권한만 가진 API 토큰이고 권한은 600이다.
# 종료 코드: 0 성공, 1 certbot 실패, 2 입력 오류
set -uo pipefail

cd "$(dirname "$0")/../.." || exit 1

invalid() {
    echo "$1" >&2
    exit 2
}

if [ "$#" -ne 1 ] || { [ "$1" != staging ] && [ "$1" != production ]; }; then
    invalid "사용법: TLS_DOMAIN=<이름> TLS_EMAIL=<이메일> CLOUDFLARE_CREDENTIALS_FILE=<토큰 파일의 절대 경로> ops/tls/issue-cert.sh staging|production"
fi
mode=$1

domain=${TLS_DOMAIN:-}
email=${TLS_EMAIL:-}
credentials=${CLOUDFLARE_CREDENTIALS_FILE:-}

# 소문자 이름표를 점으로 이은 이름만 받는다. 와일드카드와 주소(IP)는 이 스크립트가 다루지 않는다.
label='[a-z0-9]([a-z0-9-]*[a-z0-9])?'
if ! [[ $domain =~ ^${label}(\.${label})+$ ]] || [ "${#domain}" -gt 253 ] || ! [[ ${domain##*.} =~ [a-z] ]]; then
    invalid "TLS_DOMAIN이 올바른 도메인 이름이 아니다(소문자, 점으로 이은 이름, 와일드카드와 IP 제외): '${domain}'"
fi
email_pattern='^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$'
if ! [[ $email =~ $email_pattern ]]; then
    invalid "TLS_EMAIL이 올바른 이메일 주소가 아니다: '${email}'"
fi

if [[ $credentials != /* ]]; then
    invalid "CLOUDFLARE_CREDENTIALS_FILE은 토큰 파일의 절대 경로여야 한다: '${credentials}'"
fi
if [ ! -f "$credentials" ]; then
    invalid "토큰 파일이 없다: ${credentials}"
fi
# 소유자 말고는 읽거나 쓸 수 없어야 한다. 토큰은 이 존의 DNS를 바꿀 수 있다.
permissions=$(ls -lLd "$credentials" | cut -c2-10)
if [[ ${permissions:3:6} != "------" ]]; then
    invalid "토큰 파일은 소유자만 읽을 수 있어야 한다(chmod 600): ${credentials} (${permissions})"
fi
if grep -Eq '^[[:space:]]*dns_cloudflare_(api_key|email)[[:space:]]*=' "$credentials"; then
    invalid "전역 API 키(dns_cloudflare_api_key)는 계정 전체 권한이라 쓰지 않는다. 이 존의 DNS 편집 권한만 가진 API 토큰을 dns_cloudflare_api_token으로 쓴다"
fi
if ! grep -Eq '^[[:space:]]*dns_cloudflare_api_token[[:space:]]*=[[:space:]]*[^[:space:]]+' "$credentials"; then
    invalid "토큰 파일에 'dns_cloudflare_api_token = <토큰>' 줄이 없다: ${credentials}"
fi

# compose 파일이, 호출할 때 환경으로 받은 CLOUDFLARE_CREDENTIALS_FILE을 가져다 토큰 파일을 certbot 컨테이너에만 읽기 전용으로 마운트한다.

# 스테이징과 운영은 인증서 이름이 달라야 한다. 같으면 나중에 운영 발급이 스테이징 인증서를 "아직 갱신 시기가 아니다"라며 그대로 둔다.
name=$domain
staging=()
if [ "$mode" = staging ]; then
    name="${domain}-staging"
    staging=(--staging)
else
    echo "운영 발급: 도메인 이름이 공개 인증서 투명성 로그에 영구히 남고, 같은 이름은 7일에 5번까지만 발급된다."
fi

certbot=(docker compose --profile tls run --rm certbot)

if ! "${certbot[@]}" certonly --non-interactive --agree-tos --no-eff-email --email "$email" \
    --dns-cloudflare --dns-cloudflare-credentials /run/secrets/cloudflare.ini \
    --cert-name "$name" -d "$domain" --deploy-hook "sh /hooks/deploy-hook.sh" ${staging[@]+"${staging[@]}"}; then
    echo "certbot이 실패했다. 위 메시지를 확인한다." >&2
    exit 1
fi

"${certbot[@]}" certificates

# 스테이징 인증서는 nginx 볼륨에 넣지 않으므로 운영 발급만 볼륨의 파일이 쓸 만한지 본다(훅이 넣었는지, 만료일, 키 짝, 이름).
if [ "$mode" = production ]; then
    if ! docker compose --profile tls run --rm -e "TLS_DOMAIN=${domain}" --entrypoint sh certbot /hooks/check-cert.sh; then
        echo "발급은 끝났지만 볼륨의 인증서 점검에 실패했다. 위 FAIL 항목을 고친 뒤 배포한다." >&2
        exit 1
    fi
fi
