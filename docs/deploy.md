# 배포 문서

경중또늦네를 서버에 올리고 갱신하는 방법과 그렇게 한 이유를 적는다. 서버 쪽 준비(사용자, 키, 설치)는 한 번만 하고, 그 뒤의 배포는 main에 머지하면 저절로 된다(#61. 사람이 버튼으로 할 수도 있다). 스크립트와 SSH 제한, 롤링, 롤백은 로컬에서 진짜 docker와 임시 sshd로 확인했다. 서버와 GitHub 러너에서 처음 해 보는 것은 첫 배포(#14)에서 확인하고 이 문서에 반영한다.

이 저장소는 공개라서 서버 주소, 같은 서버의 다른 서비스가 쓰는 포트, 서버의 보안 상태는 여기에 적지 않는다. 그런 기록은 저장소 밖에 둔다.

## 한눈에 보기
```
GitHub Actions의 deploy 워크플로 (main의 CI가 성공하면 자동, 또는 수동 실행. main 브랜치만)
  ├─ build 잡: ARM 러너에서 이미지 두 개(서버, 백업)를 빌드해 ghcr.io에 올린다      ops/build-push.sh
  ├─ deploy 잡: SSH로 서버에 사전 점검, 배포, 배포 뒤 점검을 요청한다              ops/remote-deploy.sh
  │     서버: sshd 강제 명령 → 락 → 서버 파일을 그 커밋으로 맞춤 → 배포              ops/ssh-deploy.sh → ops/lock-run.py → ops/release.sh → ops/sync-repo.sh, ops/deploy.sh
  │           이미지 받기 → 배포 직전 백업 → 교체(worker는 내렸다 올림, api는 롤링) → 확인 → 실패하면 이미지와 설정을 롤백
  └─ notify 잡: 결과를 디스코드로 알린다                                         ops/notify-deploy.sh
```
- 서버는 코드를 빌드하지 않는다. 같은 서버의 다른 서비스(모각작)의 CPU와 메모리를 쓰지 않으려고 완성된 이미지를 받기만 한다.
- 이미지 태그는 커밋 해시이고 `latest`는 만들지 않는다. 롤백은 이전 커밋 해시로 같은 배포를 다시 하는 것이다.
- main에 머지하면 CI가 끝난 뒤 자동으로 배포한다(아래 "자동 배포"). 저장소 변수 `AUTO_DEPLOY`로 끄고 켠다.

## 구성 요소
| 파일 | 어디서 | 하는 일 |
|---|---|---|
| `.github/workflows/deploy.yml` | GitHub | 위 흐름을 잇는다. 로직은 아래 스크립트에 있고 이 파일은 연결만 한다 |
| `ops/build-push.sh` | 러너 | 서버와 백업 이미지를 `linux/arm64`로 **둘 다 빌드한 뒤** 올린다 |
| `ops/remote-deploy.sh` | 러너 | 고정한 호스트 키로 접속해 `preflight`, `deploy`(자동이면 `auto`), 배포 뒤 `preflight`를 차례로 요청하고 종료 코드의 뜻을 알려준다 |
| `ops/ssh-deploy.sh` | 서버 | 배포 키의 강제 명령. `deploy <태그>`, `auto <태그>`, `preflight [<태그>]`만 받고 나머지는 거부, 호출 기록을 남긴다 |
| `ops/lock-run.py` | 서버 | 배포가 한 번에 하나만 돌게 파일 락을 잡는다 |
| `ops/preflight.sh` | 서버 | 읽기 전용 사전 점검(Docker, Compose 2.24 이상, python3, 포트, 디스크 8GB, 메모리 4GB, `.env`, 인증서 토큰 파일, 레지스트리, 이미지 태그, 이웃 서비스 상태) |
| `ops/auto-deploy-gate.sh` | 러너 | 자동 배포를 할지 정한다. `AUTO_DEPLOY`가 정확히 `true`이고 CI가 통과한 커밋이 main의 끝 커밋일 때만 |
| `ops/release.sh` | 서버 | 서버 파일을 배포할 커밋으로 맞춘 뒤 그 커밋의 `deploy.sh`를 부른다. 자동 배포면 바뀐 것이 없을 때 건너뛰고, 배포할 때만 사전 점검을 한다 |
| `ops/sync-repo.sh` | 서버 | 서버 저장소를 main에 머지된 그 커밋으로 맞춘다. 서버에서 고친 파일이 있으면 멈춘다 |
| `ops/deploy.sh` | 서버 | 이미지 받기, 배포 직전 백업, 교체, 확인(worker, nginx, 스모크), 롤백(이전 커밋을 알면 설정 파일도) |
| `ops/rolling.sh` | 서버 | api 복제본을 한 개씩 교체(`deploy.sh`가 부른다) |
| `ops/smoke.sh` | 서버 | 배포 직후 확인(worker 헬스, Prometheus 타깃과 api 2개, 운행 시간이면 실제로 수집하는지, nginx를 거친 공개 API) |
| `ops/prune-images.sh` | 서버 | 우리 이미지의 오래된 태그만 정리(최신 2개와 실행 중인 것은 남김) |
| `ops/notify-deploy.sh` | 러너 | 배포 결과를 디스코드로 알린다(배포할 변경이 없으면 알리지 않음) |

`docker-compose.yml`과 `docker-compose.prod.yml`이 서버 구성이고, `docker-compose.alerting.yml`은 알림을 켤 때만 더한다. `docker-compose.local.yml`, `docker-compose.nginx-test.yml`, `docker-compose.backup-test.yml`은 로컬과 시험 전용이라 서버 `.env`의 `COMPOSE_FILE`에 넣지 않는다.

## 같은 서버를 쓰므로 지키는 것
경중은 모각작이 운영 중인 서버에 **추가만** 하는 방식으로 올린다(트레이드오프 3.35).
- 모각작의 컨테이너, 포트, 설정을 건드리지 않는다. 서버 재부팅, Docker 데몬 재시작, 서버 전체 정리 명령은 쓰지 않는다. 이 중 하나라도 모각작을 멈출 수 있다.
- 우리 포트는 호스트의 `127.0.0.1`에만 열고, 공개하는 것은 Cloudflare가 보내는 HTTPS를 받는 포트 하나뿐이다. 운영자는 SSH 터널로 접근한다.

  | 서비스 | 호스트 포트 | 비고 |
  |---|---|---|
  | nginx | `127.0.0.1:8088` | 운영자 접속과 헬스체크용 HTTP |
  | nginx | `8443`(모든 주소) → 컨테이너 443 | Cloudflare가 보내는 HTTPS를 받는다. 호스트의 80과 443은 같은 서버의 다른 서비스가 써서 8443을 쓰고 Cloudflare의 Origin Rule이 이 포트로 보낸다(#39). 오라클 보안 목록에서 출발지를 Cloudflare 대역으로 제한한다. 공개 포트는 이것 하나뿐이어야 하고 `ComposeProdOverlayTest`가 지킨다 |
  | Prometheus | `127.0.0.1:${PROMETHEUS_HOST_PORT}` | 서버 `.env`에서 `9091`로 둔다(기본 9090은 겹칠 수 있다) |
  | Grafana | `127.0.0.1:3000` | |

  nginx는 `tls-certs` 볼륨의 `fullchain.pem`과 `privkey.pem`이 없거나 서로 맞지 않으면 **뜨지 않는다**(평문으로만 조용히 뜨지 않게 일부러 그렇게 했다). 그래서 이 설정을 처음 배포하기 전에 볼륨에 인증서가 있어야 한다. 첫 발급 방법은 아래 "7. TLS 인증서 첫 발급"에 있다. 자동 갱신은 `certbot-renew` 컨테이너가 하고(7절), 사전 점검은 볼륨 안을 읽지 못해서 인증서를 확인하지 않는다(대신 운영 발급 직후 `check-cert.sh`가 점검한다).

  배포 전 `preflight`가 이 포트들이 비어 있는지 본다. 같은 서버의 다른 서비스가 쓰는 포트 목록은 저장소 밖의 점검 기록에 있다.
- 컨테이너는 CPU 우선순위(`cpu_shares`)를 낮게, 메모리 부족 때 먼저 죽을 순서(`oom_score_adj`)를 높게 주고, 새 권한을 얻지 못하게(`no-new-privileges`) 했다. 우리 이미지의 컨테이너는 리눅스 권한도 모두 뺐다.
- 우리 이미지에는 `project=gyeongjung` 라벨이 있고, 정리는 이 라벨이 붙은 것만 한다.

## 서버 준비 (한 번만, 관리 계정에서)
서버에 쓰는 모든 단계는 사용자의 승인을 받고 한 번에 하나씩 한다.

### 1. 배포 사용자와 설치 폴더
배포 키가 유출돼도 피해를 줄이려고, 배포 전용 사용자를 따로 만들고 SSH로는 **강제 명령에 적힌 일만** 하게 한다(아래 4).

```
sudo adduser --disabled-password --gecos "" gyeongjung-deploy
sudo usermod -aG docker gyeongjung-deploy
sudo mkdir -p /opt/gyeongjung && sudo chown gyeongjung-deploy: /opt/gyeongjung
sudo -H -u gyeongjung-deploy git clone https://github.com/KTH1007/gyeongjung-server.git /opt/gyeongjung
```
- `/opt/gyeongjung`은 **배포 사용자 소유**다(#61, 2026-12-15 결정). 배포가 서버 파일을 배포할 커밋으로 직접 맞추기 때문이다(아래 "자동 배포"). 관리자가 git 명령을 쓸 때도 `sudo -H -u gyeongjung-deploy git ...`로 한다(관리 계정으로 하면 git이 소유자가 다른 저장소라며 거부한다).
- 전에는 이 폴더를 관리 계정 소유로 두고 배포 사용자가 스크립트를 고칠 수 없게 했다. 그러나 배포 사용자는 docker 그룹이라 사실상 root이고, 키로 할 수 있는 일은 이미 강제 명령이 막는다. 그래서 막는 자리를 파일 권한에서 **"main에 머지된 커밋만 서버에 놓는다"**(`ops/sync-repo.sh`)와 **강제 명령 줄을 배포 사용자가 바로 고치지 못함**(`authorized_keys`는 root 소유. `.ssh` 폴더가 배포 사용자 소유면 파일을 통째로 바꿔 놓을 수는 있다)으로 옮겼다. 남는 위험은 "main에 머지할 수 있는 사람이 서버를 바꿀 수 있다"이고, main은 PR과 CI 통과 없이는 바뀌지 않는다(GitHub 규칙 `protect-main`). GitHub 계정이 털리면 서버도 털리므로 GitHub 2단계 인증을 켠다.
- 강제 명령 줄을 배포 사용자가 고칠 수 없는지 확인한다. "쓸 수 없음"이 나와야 한다.
  ```
  f=~gyeongjung-deploy/.ssh/authorized_keys
  sudo -u gyeongjung-deploy test -w "$f" && echo "쓸 수 있음(잘못) $f" || echo "쓸 수 없음 $f"
  ```
- 서버에 `python3`와 `curl`이 있어야 한다(`rolling.sh`, `lock-run.py`, `smoke.sh`가 쓴다). `preflight`가 `python3`는 락이 쓰는 `fcntl`까지 불러와서 확인한다.

### 2. Docker Compose v2
서버에 `docker compose`(v2)가 없다. Docker 데몬은 건드리지 않고 **배포 사용자의 홈에만** 설치한다. 2.24 이상이 필요하다(`docker-compose.prod.yml`의 `!reset`).
- **서버에 `docker-compose`(v2 단독 실행 파일, 2.24 이상)가 이미 있으면 그것을 복사한다.** 다운로드와 체크섬 대조가 필요 없고 원본은 건드리지 않는다.
  ```
  sudo install -d -m 755 -o gyeongjung-deploy -g gyeongjung-deploy ~gyeongjung-deploy/.docker ~gyeongjung-deploy/.docker/cli-plugins
  sudo install -m 755 -o gyeongjung-deploy -g gyeongjung-deploy "$(command -v docker-compose)" ~gyeongjung-deploy/.docker/cli-plugins/docker-compose
  sudo sha256sum "$(command -v docker-compose)" ~gyeongjung-deploy/.docker/cli-plugins/docker-compose   # 두 값이 같아야 한다
  ```
- 없으면 Docker Compose 릴리스 페이지에서 ARM64용 바이너리와 체크섬 파일을 받아 **체크섬을 대조한 뒤** 같은 위치에 실행 권한(755)으로 둔다.
- 확인: `sudo -u gyeongjung-deploy docker compose version`과 `sudo -u gyeongjung-deploy docker info`(데몬 접근). 2.24.0이 최소 버전이라, 저장소를 받은 뒤 `preflight`의 compose 설정 점검이 통과하는지도 본다.

### 3. 서버 `.env` (사용자가 직접 작성, 권한 600, 소유자는 배포 사용자)
```
sudo install -m 600 -o gyeongjung-deploy -g gyeongjung-deploy /dev/null /opt/gyeongjung/.env
```
- 로컬 `.env`를 복사하지 않는다. 복사하면 local 오버레이와 재생용 설정으로 뜬다. `preflight`가 권한 600, 필수 값, prod 오버레이 포함, 로컬용(`docker-compose.local.yml`)과 시험용(`*-test.yml`) 오버레이 제외를 확인한다.
- 담을 것(비밀은 이 파일에만 있고 저장소에 올리지 않는다):
  ```
  COMPOSE_FILE=docker-compose.yml:docker-compose.prod.yml:docker-compose.alerting.yml
  DB_USERNAME=gyeongjung
  DB_PASSWORD=<강한 값>
  GRAFANA_ADMIN_PASSWORD=<강한 값>
  ENVIRONMENT_NAME=prod
  DISCORD_WEBHOOK_URL=<prod 웹훅>
  PROMETHEUS_HOST_PORT=9091
  # 같은 서버의 다른 서비스 건강 확인 주소. 200이 아니면 사전 점검이 배포를 막는다(비우면 건너뜀)
  NEIGHBOR_HEALTH_URL=<다른 서비스의 건강 확인 주소>
  # 서버 밖 백업을 켤 때: OFFSITE_URL과 RCLONE_CONFIG_OFFSITE_* (아래 "서버 밖 백업")
  # 서버 인증서 자동 갱신(7절). Cloudflare API 토큰 파일의 절대 경로. 없으면 갱신 컨테이너가 갱신 때 실패한다
  CLOUDFLARE_CREDENTIALS_FILE=<토큰 파일의 절대 경로>
  ```
- 사전 점검(`ops/preflight.sh`)은 `.env`를 실행하지 않고 읽으며, Compose가 같은 값으로 읽는 표기(값을 감싼 따옴표, `=` 주변 공백, `export`, 값 뒤의 ` #` 주석)를 같은 값으로 읽는다. `=` 바로 뒤의 `#`은 주석이 아니라 값이다. 따옴표로 감싼 값은 첫 번째 닫는 따옴표에서 끝나고 그 뒤는 무시하며, 큰따옴표 안의 `\"`는 따옴표 문자로 읽는다(`\n` 같은 다른 이스케이프는 해석하지 않는다). Compose 5.1.1로 확인했고 서버의 Compose 2.24.0은 확인하지 못했다. 지원하지 않는 표기는 `KEY: 값`(콜론 구분, Compose 5.1.1은 읽지만 서버의 2.24.0이 받는지 확인하지 못했다)과 탭 뒤의 `#`(Compose는 값으로 두는데 우리는 주석으로 자른다)다. 이웃 주소를 읽지 못하면 점검이 `SKIP`으로 보이고, 필수 키와 `COMPOSE_FILE`은 읽지 못하면 실패해서 배포가 막히므로 안전하다. `.env`에는 `KEY=값`으로 쓴다.
- prod 웹훅은 서버 `.env`에만 둔다. 시험과 점검에서 prod 디스코드 채널로 테스트 메시지를 보내지 않는다.

### 4. 배포 키와 강제 명령
키 쌍은 믿을 수 있는 내 컴퓨터에서 만든다. CI가 비밀번호 없이 써야 하므로 비밀번호를 걸지 않고, 대신 키가 할 수 있는 일을 서버의 강제 명령으로 가둔다.
```
ssh-keygen -t ed25519 -N "" -C gyeongjung-deploy -f ./gyeongjung-deploy
```
서버의 `~gyeongjung-deploy/.ssh/authorized_keys`에 아래 한 줄을 넣는다(소유자는 root, 권한 644. 배포 사용자가 자기 제한을 고치지 못하게). 공개 키는 `gyeongjung-deploy.pub`이다.
```
command="/opt/gyeongjung/ops/ssh-deploy.sh ghcr.io/<소유자 소문자>",no-pty,no-port-forwarding,no-agent-forwarding,no-X11-forwarding,no-user-rc ssh-ed25519 AAAA... gyeongjung-deploy
```
- 레지스트리는 이 줄의 인자로 고정돼 호출자가 바꿀 수 없다. ghcr는 소문자 이름만 받는다(`KTH1007` → `kth1007`).
- 이 키로는 `deploy <태그>`, `auto <태그>`, `preflight [<태그>]`만 실행된다. 다른 명령, 셸, 포트 포워딩, pty는 거부된다. 태그는 main에 머지된 커밋이어야 하고 아니면 서버 파일을 바꾸지 않고 10으로 끝난다.

### 5. GitHub 설정 (사용자가 직접)
저장소 Settings → Secrets and variables → Actions에 비밀 4개를 등록한다. 개인 키 파일은 아래 6단계의 확인이 끝난 뒤에 지운다.

| 이름 | 값 |
|---|---|
| `DEPLOY_HOST` | 서버 호스트 이름이나 IP |
| `DEPLOY_USER` | `gyeongjung-deploy` |
| `DEPLOY_SSH_KEY` | 개인 키 파일 내용 전체 |
| `DEPLOY_KNOWN_HOSTS` | 서버 호스트 키 한 줄(`<호스트> ssh-ed25519 AAAA...`) |
| `DEPLOY_DISCORD_WEBHOOK_URL` | 배포 결과 알림용 디스코드 웹훅(선택, #61). 없으면 알리지 않는다. 서버의 `DISCORD_WEBHOOK_URL`과 따로 만들기를 권한다. 하나가 유출됐을 때 다른 쪽을 그대로 둘 수 있다 |

변수(Variables) 탭에는 `AUTO_DEPLOY`를 둔다. 값이 정확히 `true`일 때만 자동 배포를 한다(아래 "자동 배포"). 대소문자도 구분한다(`TRUE`는 꺼진 것).

호스트 키는 믿을 수 있는 곳에서 받아 **지문을 서버와 대조**한다. 서버에서 `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`로 지문을 보고, 내 컴퓨터에서 `ssh-keyscan -t ed25519 <호스트>`로 받은 키의 지문(`ssh-keygen -lf -`)과 같은지 본다. 워크플로는 이 값으로 호스트 키를 고정하고 처음 보는 호스트나 다른 키는 접속하지 않는다.

ghcr 패키지(`gyeongjung-server`, `gyeongjung-backup`)는 **공개**로 둔다. 서버에 토큰을 저장하지 않으려는 것이고, 코드가 이미 공개이며 이미지에는 비밀이 들어 있지 않다. 첫 푸시 뒤 Packages 화면에서 두 패키지의 공개 여부를 확인하고, 비공개이면 패키지 설정(Package settings → Change visibility)에서 둘 다 공개로 바꾼다.

### 6. 준비가 끝났는지 확인
믿을 수 있는 컴퓨터에서 배포 키로 직접 접속해 본다.
```
ssh -i ./gyeongjung-deploy gyeongjung-deploy@<호스트> preflight     # 사전 점검이 돈다
ssh -i ./gyeongjung-deploy gyeongjung-deploy@<호스트> ls            # 거부(종료 코드 126)
ssh -i ./gyeongjung-deploy gyeongjung-deploy@<호스트>               # 셸도 거부(126)
```
`preflight`의 FAIL 항목을 모두 고친다. 확인이 끝나면 **개인 키 파일(`gyeongjung-deploy`)을 지운다.** 키는 GitHub 비밀에만 남긴다.

### 7. TLS 인증서: 첫 발급은 사용자가 직접(새 nginx를 처음 배포하기 전에 한 번), 이후는 자동 갱신
nginx는 `tls-certs` 볼륨에 인증서가 없으면 뜨지 않는다. Let's Encrypt에서 DNS 검증으로 발급한다(80번 포트를 같은 서버의 다른 서비스가 써서 HTTP 검증은 쓸 수 없다). 발급 스크립트 `ops/tls/issue-cert.sh`는 가짜 docker로 시험했고, 2026-12-02에 서버에서 스테이징과 운영 발급을 한 번씩 해서 확인했다(아래 절차는 그때 실제로 한 순서다).
1. Cloudflare에서 이 존의 `Zone → DNS → Edit` 권한만 가진 API 토큰을 만든다. 전역 API 키는 쓰지 않으며 스크립트도 거절한다.
2. 서버의 저장소 밖에 파일을 만든다. 내용은 `dns_cloudflare_api_token = <토큰>` 한 줄이고 권한은 600이다. 발급과 갱신을 배포 사용자 권한으로 돌리므로 소유자는 배포 사용자(`gyeongjung-deploy`)로 하고 그 홈에 둔다(예: `/home/gyeongjung-deploy/cloudflare.ini`). 관리 계정에서 빈 파일을 먼저 만들고(`sudo install -m 600 -o gyeongjung-deploy -g gyeongjung-deploy /dev/null <경로>`), 토큰은 명령줄과 셸 기록에 남지 않게 `read -rsp 'Cloudflare 토큰: ' T`로 받아 `printf 'dns_cloudflare_api_token = %s\n' "$T" | sudo tee <경로> > /dev/null`로 넣고 `unset T`를 한다. 파일 크기나 가린 줄만 보면 토큰이 빈 파일도 통과하므로(2026-12-02에 그런 일이 있었다, 접두 27자와 줄바꿈 1자인 28바이트) `sudo awk -F' = ' '{print length($2)}' <경로>`로 토큰 글자 수가 0이 아닌지 본다. 토큰은 채팅과 저장소에 올리지 않는다.
3. 스테이징(시험용 서버)으로 먼저 돌린다. 이 인증서는 브라우저와 Cloudflare가 믿지 않아서 nginx 볼륨에는 들어가지 않는다.
   ```
   cd /opt/gyeongjung
   sudo -H -u gyeongjung-deploy env TLS_DOMAIN=api.<도메인> TLS_EMAIL=<이메일> CLOUDFLARE_CREDENTIALS_FILE=<토큰 파일의 절대 경로> ops/tls/issue-cert.sh staging
   ```
   서버의 `docker compose` 플러그인이 배포 사용자 홈에만 있고 `.env`도 배포 사용자 소유라서 배포 사용자 권한으로 돌린다(2026-12-02에 이 방식으로 성공했다).
   성공하면 마지막에 `<도메인>-staging` 이름의 인증서 목록이 나온다. 이 과정에서 존에 `_acme-challenge` TXT 레코드가 잠깐 생겼다 지워진다.
4. 같은 명령에서 `staging`을 `production`으로 바꿔 진짜 발급을 한다. 도메인 이름이 공개 인증서 투명성 로그에 영구히 남고, 같은 이름은 7일에 5번까지만 발급된다.
5. 운영 발급이 끝나면 스크립트가 볼륨의 두 파일을 자동으로 점검한다(`ops/tls/check-cert.sh`: 파일이 있는지, 만료까지 14일 넘게 남았는지, 키가 인증서와 한 쌍인지, `TLS_DOMAIN` 이름이 있는지). 나중에 다시 보려면 `/opt/gyeongjung`에서 `sudo -H -u gyeongjung-deploy docker compose --profile tls run --rm -e TLS_DOMAIN=api.<도메인> --entrypoint sh certbot /hooks/check-cert.sh`를 돌린다(`docker compose`는 배포 사용자 권한으로 돌린다). 사전 점검(`preflight`)은 서버에 아무것도 만들지 않는 규칙이라 볼륨 안을 읽지 못해서 이 점검이 따로 있다.
6. 확인이 끝난 스테이징 인증서는 지운다: `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec certbot-renew certbot delete --cert-name api.<도메인>-staging --non-interactive`(`/opt/gyeongjung`에서, 배포 사용자 권한으로). 지우지 않으면 갱신 컨테이너가 그 인증서도 갱신 대상으로 보고 나중에 시험 서버로 갱신을 시도한다(서버에서 확인함: 처음 확인 때 "아직 갱신 시기가 아니다"로 건너뛰었다). 이름이 `-staging`으로 끝나는지 눈으로 확인하고 실행한다. 운영 인증서 이름을 쓰면 운영 인증서가 지워진다.
7. 서버 `.env`에 `CLOUDFLARE_CREDENTIALS_FILE=<토큰 파일의 절대 경로>`를 적는다. 배포가 `certbot-renew`를 띄우고, 이 값이 있어야 갱신이 된다. 값이 비면 compose가 `/dev/null`을, 없는 경로면 그 자리에 폴더를 만들어 마운트해서 갱신이 조용히 깨지므로 사전 점검이 배포 전에 막는다: 절대 경로, 파일이 있음, 소유자만 읽는 권한(600), `dns_cloudflare_api_token` 줄에 값이 있음을 확인한다(토큰 내용은 읽어도 출력하지 않는다). 배포 직전에 인증서 자체(볼륨의 `fullchain.pem`)를 확인하지는 않는다. 사전 점검은 읽기 전용이라 컨테이너를 띄워 볼륨을 읽지 않고, 기본 스모크도 nginx를 보지 않는다. 인증서가 없어 nginx가 못 뜨면 UptimeRobot(5분)과 `tls-cert-expiry`의 "지표 없음" 알림(10분)이 잡는다.

**갱신과 알림** (2026-12-02 서버에서 확인함: 갱신 컨테이너의 첫 실행, `--dry-run`, 강제 갱신 1회로 훅 → 볼륨 → nginx 재로드 → 만료 감시, 갱신 실패 알림 도착. 만료 30일 전에 저절로 시작되는 첫 자연 갱신은 2027-01-31 무렵이라 아직 확인 전)
- 운영 인증서는 발급일부터 90일이다(2026-12-02 발급, 만료 2027-03-02). Let's Encrypt는 2027-02-10부터 기본 수명을 64일로, 2028-02-16부터 45일로 줄이므로 갱신이 시작되는 시점(남은 30일)과 만료 알림 기준(14일)이 수명에 맞는지 그때 다시 본다. `certbot-renew`가 시작하자마자 한 번, 이후 12시간마다 `certbot renew`를 돈다. 만료가 30일보다 많이 남았으면 아무것도 하지 않는다. 서버에서 갱신을 시험하는 방법은 둘이다. `--dry-run`은 DNS 검증 경로만 보고 배포 훅은 돌리지 않는다. `--force-renewal`은 훅, 볼륨, nginx 재로드까지 보지만 운영 발급 1회를 쓴다(같은 이름은 7일에 5번까지).
- 갱신되면 발급 때 certbot이 저장해 둔 훅(`deploy-hook.sh`)이 새 인증서를 `tls-certs` 볼륨에 넣고, nginx가 스스로 파일 변경을 보고 재로드한다(`CERT_RELOAD_INTERVAL`, 기본 600초). 인증서와 키가 서로 안 맞는 중간 상태는 반영하지 않고 기존 인증서로 계속 응답한다. 갱신이 성공으로 끝나도 훅이 실패해 볼륨에 못 넣을 수 있어서, 갱신 컨테이너가 매 주기마다 볼륨의 파일과 최신 인증서를 비교해 다르면 다시 넣고 못 넣으면 알린다. 갱신 컨테이너에 Docker 소켓이나 nginx와의 프로세스 공유는 주지 않았다.
- 발급과 갱신은 같은 이미지, 같은 토큰 경로(`/run/secrets/cloudflare.ini`), 같은 훅 경로(`/hooks/deploy-hook.sh`)를 써야 한다. 갱신 설정이 발급 때 그 경로들을 볼륨에 적어 두기 때문이고, `ComposeProdOverlayTest`가 지킨다.
- **갱신 실패 알림**: `certbot renew`가 실패하면 디스코드로 `[환경] 인증서 갱신에 실패했다(certbot 종료 코드 N)`를 보낸다. 실패가 이어지면 12시간마다 반복된다. 컨테이너가 죽으면 이 알림도 없다.
- **만료 임박 알림**: `blackbox_exporter`가 nginx가 실제로 내주는 인증서의 만료일을 1분마다 읽고, 남은 기간이 14일 미만이면 Grafana 규칙 `tls-cert-expiry`가 디스코드로 알린다. 갱신 컨테이너와 따로 두어서, 갱신이 조용히 멈춰도 알 수 있다. 지표가 아예 없어도(nginx나 blackbox가 안 돎) 알린다. 방문자가 받는 Cloudflare 인증서는 서버 인증서와 따로 `edge-tls-expiry` 수집 작업이 공개 주소(`https://api.<도메인>/healthz`)에 접속해 만료일을 읽고, 남은 기간이 10일 미만이면 규칙 `edge-tls-cert-expiry`가 알린다(이 서버에서 공개 주소로 나갈 수 있어야 하고, 못 나가면 지표가 없어져 같은 규칙이 알린다). 스모크의 `EXPECTED_ALERT_RULES`는 MySQL과 nginx 멈춤 규칙(#84)까지 더해 11이다.
- 메모리 한도(`certbot`과 `certbot-renew` 256MiB, `blackbox` 64MiB): 배포 직후 유휴 상태에서 `certbot-renew`와 `blackbox`는 각각 약 3.6MiB였고 스테이징과 운영 발급은 한도 안에서 끝났다. 갱신이 도는 동안의 사용량은 재지 못했다.

## 배포하기
평소에는 main에 머지하면 자동으로 배포된다(아래 "자동 배포"). 손으로 배포하는 방법은 아래와 같고, 롤백과 자동 배포를 꺼 둔 때에 쓴다.
1. GitHub → Actions → **deploy** → Run workflow. Branch는 `main`이어야 한다(다른 브랜치는 두 잡이 건너뛰어진다).
2. `tag`는 비워 둔다. 비우면 그 커밋을 ARM 러너에서 빌드해 ghcr에 올리고 같은 태그로 배포한다.
3. 서버에서 사전 점검 → 배포 → 배포 뒤 점검이 차례로 돈다. 실행 로그에 각 단계가 나오고, 서버의 `~gyeongjung-deploy/.gyeongjung/deploy.log`에 호출 기록이 남는다.

배포 한 번의 순서(`ops/release.sh`와 `ops/deploy.sh`):
0. 서버 파일(`ops/`, compose)을 배포할 커밋으로 맞춘다(`ops/sync-repo.sh`). main에 없는 커밋이거나 서버에서 고친 파일이 있으면 아무것도 바꾸지 않고 10으로 멈춘다(옛 커밋으로 되돌리는 배포도 마찬가지). `git checkout`이 파일 일부를 바꾸고 실패하면 원래 커밋으로 되돌리고 10, 되돌리지도 못하면 30이다. 그 뒤로는 **그 커밋의** `deploy.sh`가 돈다.
1. compose 설정을 읽고(api 서비스가 있는지 본다) 마운트한 설정 파일의 해시를 계산한다(`ops/config-hash.sh`). 계산하지 못하면 아무것도 바꾸지 않고 10으로 멈춘다.
2. 새 이미지 두 개를 받는다. 실패하면 백업도 하지 않고 멈춘다.
3. **배포 직전 백업**. 실패하면 배포하지 않는다(첫 배포는 DB가 아직 없어 건너뛴다).
4. worker 등 나머지를 교체한다. worker는 하나만 돌아야 해서 내렸다가 올리고, DB 마이그레이션(Flyway)은 여기서 먼저 실행된다.
   - 수집 공백(#9): 2026-12-20 배포에서 옛 worker의 마지막 수집부터 새 worker의 첫 수집까지 37.1초였다. 새 worker가 뜨자마자 수집해서 평소 간격(60초)보다 짧았고 빠진 차례가 없다. 교체 시작부터 첫 수집까지 약 10초라, 다음 차례 직전에 교체해도 간격 + 약 10초로 끊김 기준(5분)에 한참 못 미친다. 그래서 worker가 바뀌는 배포를 운행 시간 밖으로 미루지 않는다. 기동 시간(로그의 `Started ... in N seconds`, 지금 7초)이 크게 늘면 다시 본다. 표본은 배포 1회와 재시작 훈련 1회(51.6초)다.
5. worker가 healthy가 될 때까지, 그다음 nginx가 healthy가 될 때까지 기다린다(각각 최대 3분). 설정 오류로 nginx가 못 뜨면 스모크의 재시도를 다 쓰기 전에 여기서 멈춘다(#61).
6. api를 한 개씩 롤링으로 교체한다. 로컬에서 약 38초 걸렸고, 그동안 보낸 조회 465건이 모두 성공했다(#116).
7. 스모크로 확인한다(Prometheus가 새 worker를 수집하기까지 걸려서 5초 간격으로 최대 20번 재시도한다. 재시도 창 95초는 Prometheus 수집 주기 15초의 세 배와 가장 긴 서울 호출 간격 90초보다 길다. 스모크가 계속 실패하는 배포는 이 창을 다 쓴 뒤 롤백하므로 롤백까지 약 95초 이상 걸린다). 수집 검사는 한 번도 부르지 않았을 때만 실패하고, 서울 장애나 하루 예산 소진은 되돌려도 같아서 경고만 한다. 01:00~05:00에는 건너뛴다(#12). api는 Prometheus에 2개가 보이고 nginx를 거친 공개 경로 두 개가 200이어야 한다. 새로 뜬 api 2개가 Prometheus에 보이기까지 로컬에서 35초 걸렸다(#116).
8. 성공하면 오래된 이미지를 정리한다. 실패하면 서버 파일을 이전 버전의 커밋으로 되돌리고(되돌리지 못하면 지금 파일 그대로) 이전 이미지로 같은 순서를 다시 실행해 롤백한다.
9. 이웃 컨테이너를 배포 전과 비교한다(#94, `ops/release.sh`). 우리 compose 프로젝트(`gyeongjung`)가 아닌 모든 컨테이너의 ID, 상태, 시작 시각, 재시작 횟수, 요청한 포트, 실제로 받은 포트를 배포 직전과 직후에 적어 비교한다. 요청한 호스트 포트가 비어 있으면 docker가 고른 포트는 요청한 쪽에 남지 않아서 둘 다 적는다. 다르면 13으로 알리고 **롤백하지 않는다**(우리 탓인지 알 수 없고 우리를 되돌려도 이웃이 낫지 않는다. 롤백된 배포는 20을 지키고 같은 메시지와 차이 파일을 남긴다). 공개 저장소라 워크플로 로그도 공개되므로 로그에는 "다르다"와 개수(배포 전 몇 개 중 몇 개가 바뀌거나 사라졌고 새 컨테이너가 몇 개인지. 다시 만들어진 컨테이너는 ID가 바뀌어 양쪽에 하나씩 잡힌다), 차이 파일 이름만 쓰고, 무엇이 바뀌었는지는 서버의 `~gyeongjung-deploy/.gyeongjung/neighbors-<시각>.txt`(권한 600)에만 남긴다. docker 오류 메시지에도 이웃 ID가 담기므로 버린다. 차이 파일을 쓰지 못하면 13은 그대로 두고 "저장하지 못했다"고 알린다. 목록을 읽지 못하면(목록을 받은 직후 이웃이 지워진 경우 포함) 비교를 건너뛰고 배포는 한다. 이웃이 배포 도중 스스로 바뀌면(자체 배포 등) 오경보가 날 수 있다. 이 비교는 서버에 이미 있는 `release.sh`가 하므로 이 기능이 서버에 놓인 **다음 배포부터** 동작한다.
10. 러너가 사전 점검을 한 번 더 돌려 이웃 서비스(헬스 주소)와 서버 자원이 멀쩡한지 본다(성공, 13, 롤백일 때).

자동 배포는 러너의 사전 점검을 하지 않는다. 서버가 0번에서 배포할 변경이 있다고 정한 뒤 새 커밋의 `preflight.sh`를 락 안에서 돌리고, 막히면 서버 파일을 되돌리고 12로 끝난다. 문서만 바뀐 머지가 이웃 서비스 이상 같은 이유로 막혀 실패 알림이 가지 않게 하려는 것이다(CodeRabbit 지적).

결과는 종료 코드로 알려주고 워크플로 로그에 뜻이 적힌다.

| 코드 | 뜻 | 서버 상태 |
|---|---|---|
| 0 | 성공 | 새 버전 |
| 4 | 자동 배포인데 배포할 변경이 없음(문서와 시험만 바뀜, 이미 배포된 버전). 실패가 아니다 | 서버 파일만 최신, 컨테이너는 그대로 |
| 13 | 배포는 성공했지만 배포 뒤 점검이 실패하거나 이웃 컨테이너가 배포 전과 다름 | 새 버전. 이웃 서비스와 자원을 지금 본다 |
| 12 | 사전 점검이 막아서 배포를 시작하지 않음(자동 배포는 서버가 배포하기로 정한 뒤 점검) | 바뀌지 않음(서버 파일도 원래 커밋) |
| 10 | 배포 전 단계에서 멈춤(서버 파일 맞추기, 이미지 받기, 배포 직전 백업, compose 설정) | 바뀌지 않음(서버 파일도 원래 커밋) |
| 11 | 다른 배포가 진행 중 | 영향 없음 |
| 20 | 새 버전이 확인을 통과하지 못해 **이전 버전으로 되돌림** | 이전 버전(이미지와 설정 파일) |
| 30 | 롤백도 실패했거나 되돌릴 이전 버전이 없음(첫 배포 실패), 또는 서버 파일을 바꾸다 실패하고 되돌리지도 못함 | 조사용으로 그대로 둠, 수동 조치 필요 |
| 126 | 서버가 명령을 거부(강제 명령 설정 확인) | 영향 없음 |
| 255 | SSH 연결 실패(호스트 키 불일치 포함)이거나 배포 도중 연결이 끊김 | **확인 필요.** 끊겨도 서버의 배포는 끝까지 가므로 `deploy.log`와 도는 이미지 태그를 본다 |

각 코드의 대응은 `docs/runbook.md`의 "배포 실패 대응"에 있다.

### 자동 배포 (#61)
main에 머지하면 사람이 누르지 않아도 배포된다. 2026-12-15에 정한 것: **모든 변경(앱, `ops/`, compose, DB 마이그레이션)을 승인 없이 자동으로** 배포하고, 서버 폴더는 배포 사용자 소유로 바꾼다. 혼자 운영하고 머지가 곧 배포 결정이라 승인 버튼은 같은 사람이 한 번 더 누르는 것뿐이어서다. 대신 실패하면 이미지와 설정을 함께 되돌리고 결과를 디스코드로 알린다.

- **언제 도나**: main에 push된 커밋의 `ci` 워크플로가 **성공**으로 끝나면 deploy 워크플로가 돈다(`workflow_run`). 먼저 `gate` 잡(`ops/auto-deploy-gate.sh`)이 저장소 변수 `AUTO_DEPLOY`가 정확히 `true`인지와 그 커밋이 **지금 main의 끝 커밋**인지 본다. 스위치를 워크플로 표현식으로 비교하지 않는 이유는 표현식의 문자열 비교가 대소문자를 가리지 않아 `TRUE`도 통과하기 때문이다(CodeRabbit 지적). 끝 커밋이 아니면(옛 커밋의 CI를 다시 돌렸거나, CI가 도는 사이 다른 PR이 머지됨) 비켜서고 끝 커밋의 배포가 뒤따른다. 게이트가 main의 끝 커밋을 알지 못하면 배포하지 않고 디스코드로 알린다. PR의 CI, 실패한 CI, 포크에서 온 실행은 배포하지 않는다(`workflow_run`의 `branches`는 PR의 브랜치 이름도 맞추므로 push와 저장소를 따로 확인한다).
- **무엇을 배포하나**: CI가 통과한 **그 커밋**을 빌드하고 서버 파일도 그 커밋으로 맞춘다. 그 사이 다른 PR이 머지돼도 섞이지 않는다.
- **건너뛰는 경우**(종료 코드 4, 알림 없음): 지금 도는 버전과 비교해 바뀐 파일이 모두 `docs/`, `*.md`, `.github/`, `*/src/test/`, `*/src/testFixtures/`이면 컨테이너를 건드리지 않고 서버 파일만 맞춘다. 배포할 커밋이 도는 버전과 같거나 더 옛것이면(CI가 늦게 끝난 옛 커밋) 아무것도 바꾸지 않는다. 비교 기준은 서버 저장소가 아니라 **지금 도는 worker의 이미지 태그**다. 비교에 실패하거나 모르는 경로가 하나라도 있으면 배포한다. 문서만 바뀐 머지도 이미지는 빌드한다(약 2분, ghcr에 태그가 하나 는다). 빌드 전에 판단하려면 워크플로가 서버 상태를 알아야 해서 단순하게 두었다.
- **사람이 누르는 배포는 항상 배포한다**(롤백 포함). `tag`에 옛 커밋을 넣으면 이미지와 함께 서버 파일도 그 커밋으로 돌아간다. 단, 자동 갱신이 생기기 전(이 기능이 들어간 커밋보다 앞)의 커밋은 서버 파일을 그대로 두고 이미지만 바꾼다. 파일까지 되돌리면 서버의 배포 스크립트가 이 기능이 없던 때로 돌아가서 다음 자동 배포가 막힌다.
- **결과 알림**(`ops/notify-deploy.sh`, GitHub 비밀 `DEPLOY_DISCORD_WEBHOOK_URL`): 성공, 롤백(20), 수동 조치 필요(30), 배포 뒤 점검 실패(13), 사전 점검 거부(12), 결과 확인 불가(255), 게이트와 빌드 실패를 보낸다. 사람이 누른 배포도 알린다. 비밀이 없으면 보내지 않는다. CI 자체가 실패하면 배포 워크플로가 돌지 않으니 그 실패는 GitHub의 CI 알림으로 본다.
- **서버 파일 맞추기**(`ops/sync-repo.sh`): GitHub에서 main을 받아 배포할 커밋이 main에 머지된 것인지 확인하고 `git checkout`한다. `.env`처럼 git이 모르는 파일은 건드리지 않는다. 서버에서 손으로 고친 추적 파일이 있으면 덮어쓰지 않고 멈춘다(10). 이미 아는 커밋이면 GitHub에 닿지 못해도 그 커밋으로 맞춘다(롤백용). 강제 명령의 `umask 077`을 물려받으면 새 파일이 600으로 생겨 다른 사용자로 도는 컨테이너(Prometheus, Grafana)가 설정을 못 읽으므로 `umask 022`로 바꿔서 쓴다.
- **서버 `.env`는 배포가 옮기지 않는다.** git이 모르는 파일(`.gitignore`)이라 서버 파일을 맞출 때 그대로 남고, 새 값도 들어가지 않는다. 그래서 **새 환경변수가 필요한 변경은 머지 전에 서버 `.env`에 먼저 넣는다**(아래 "시크릿 교체"의 "`.env`에 값을 넣는 방법"). 같은 PR에서 `.env.example`에 이름과 설명을 더한다. 순서를 거꾸로 하면 필수 변수(compose의 `${이름:?...}`)는 compose가 설정을 읽지 못해 배포가 아무것도 바꾸지 않고 10으로 멈추고, 기본값이 있는 변수는 기본값으로 배포된다. 사전 점검은 `.env`가 있는지, 권한이 600인지, 시험용 오버레이가 섞이지 않았는지만 보고 새 변수가 있는지는 보지 않는다. 비밀값을 GitHub에서 서버로 보내지 않는 이유는 배포 키가 정해진 명령만 실행하게 막혀 있고, 서버 전용 비밀이 GitHub에도 놓이면 유출될 곳이 늘기 때문이다.
- **끄는 법**: 저장소 Settings → Secrets and variables → Actions → Variables에서 `AUTO_DEPLOY`를 `false`로 바꾸거나 지운다. 다음 머지부터 배포하지 않는다(이미 돌고 있는 배포는 끝까지 간다). 손으로 하는 배포와 롤백은 그대로 된다.
- **한계**
  - DB 마이그레이션은 되돌리지 않는다. 롤백은 이미지와 설정 파일만 되돌린다. 마이그레이션은 expand-contract로 옛 버전과 함께 돌 수 있게 쓰고(`MigrationCompatibilityTest`), 비호환이면 `docs/runbook.md`의 복구 절차로 백업을 복원한다.
  - 새로 추가한 서비스는 롤백해도 남는다(옛 compose에 없는 서비스를 compose가 지우지 않는다). 이웃에 영향이 없으면 다음 배포까지 두고, 필요하면 `docker compose -p gyeongjung ps`로 보고 그 서비스만 멈춘다.
  - **api가 처음 들어가는 배포가 되돌아가면 실패한 버전의 api가 계속 외부 요청에 답한다**(로컬에서 재현, #116). 되돌린 compose에는 api가 없어서 `docker compose rm`이 `no such service`로 실패하므로 라벨로 찾아 지운다. 그 뒤 공개 경로는 api가 없던 때처럼 실패한다.
    ```
    sudo -H -u gyeongjung-deploy sh -c 'docker ps -aq --filter label=com.docker.compose.project=gyeongjung --filter label=com.docker.compose.service=api | xargs docker rm -f'
    ```
  - 배포 잡은 한 번에 하나만 돌고 대기는 하나만 남는다(배포 잡의 `concurrency`). 워크플로 전체에 걸면 옛 커밋의 CI 재실행이 새 커밋의 대기 중인 배포를 밀어내서, 게이트를 통과한 배포 잡에만 건다. 머지가 빠르게 이어지면 중간 커밋은 게이트에서 비켜서고 끝 커밋이 배포된다. 끝 커밋의 CI가 실패하면 그 앞 커밋도 배포되지 않는다(main이 깨진 상태이고, 고친 커밋이 머지되면 배포된다). 배포 잡만 골라 다시 실행하면 게이트를 다시 거치지 않으니 옛 실행을 다시 돌리지 않는다. GitHub에서 건너뛴 잡이 대기열에 끼지 않는다는 것은 머지 뒤 실제 실행으로 확인한다.
  - 첫 자동 배포 전에 서버에 이 기능이 있어야 한다. 서버의 강제 명령은 서버에 있는 `ops/ssh-deploy.sh`를 부르므로, 이 기능을 머지한 직후에는 관리자가 한 번 손으로 서버 저장소를 갱신한다(아래 "자동 배포 처음 켜기").

#### 자동 배포 처음 켜기 (한 번만)
1. `AUTO_DEPLOY`를 켜지 않은 채로 #61 PR을 머지한다. 이 머지는 배포되지 않는다.
2. 서버에서 폴더 소유자를 바꾸고 저장소를 갱신한다(관리 계정).
   ```
   cd /opt/gyeongjung
   git status --short                       # 추적 파일에 손으로 고친 것이 없어야 한다(있으면 멈추고 본다)
   sudo chown -R gyeongjung-deploy: /opt/gyeongjung
   sudo -H -u gyeongjung-deploy git pull --ff-only
   ls -l .env                               # 소유자 gyeongjung-deploy, 권한 -rw------- 그대로인지 본다
   ```
3. 손으로 한 번 배포해서(`tag` 비움) 새 흐름이 끝까지 도는지 본다.
4. `AUTO_DEPLOY`를 `true`로 만들고, 다음 머지가 자동으로 배포되는지(문서만 바뀐 머지면 종료 코드 4) 본다.

### 설정 파일만 바뀐 배포 (#63)
배포는 서버 폴더(`/opt/gyeongjung`)를 배포할 커밋으로 맞춘 뒤 그 파일을 쓴다(#61. 전에는 관리자가 먼저 `git pull`로 갱신해야 했다). 아래는 파일이 바뀐 서비스가 다시 만들어지게 하는 방법이다.

- **왜 필요한가**: 파일 하나를 마운트한 컨테이너는 git이 파일을 바꿔치기해도 옛 내용을 보고(Prometheus는 SIGHUP 재로드도 소용없었다), Grafana 알림 규칙은 80초가 지나도 새 파일을 읽지 않는다. `docker compose up -d`는 서비스 설정이 바뀐 것만 다시 만들고 마운트한 파일의 내용은 보지 않는다(2026-12-02 서버에서 규칙 7개로 멈춘 사건, 이슈 #63의 "조사 결과").
- **어떻게 하나**: `ops/config-hash.sh`가 서비스별로 마운트한 파일(이름과 내용)의 해시를 내고, `deploy.sh`가 이를 `CONFIG_HASH_<서비스>` 환경변수로 넘긴다. `docker-compose.yml`이 서비스 라벨 `gyeongjung.config-hash`로 달아서, 내용이 바뀐 서비스만 `up -d`에서 다시 만들어진다. 대상은 prometheus, grafana, nginx, backup, certbot-renew, blackbox다. 상태 파일을 따로 두지 않고 실행 중인 컨테이너의 라벨이 곧 기준이다. 해시가 마운트 목록을 모두 덮는지는 시험(`ConfigHashScriptTest`)이 compose에서 읽어 확인한다.
- **확인한 동작**(로컬 진짜 compose, 맥의 Docker Desktop. 서버에서는 아직 안 함): 같은 해시로 다시 올리면 컨테이너가 그대로다. Grafana 규칙 파일만 바꾸면 Grafana만 다시 만들어지고 새 규칙 제목을 읽는다. `prometheus.yml`만 바꾸면 Prometheus만 다시 만들어지고 새 `scrape_interval`을 읽는다. 둘을 함께 바꾸면 compose가 Prometheus를 83ms 먼저 시작하지만 준비될 때까지 기다리지는 않는다. 새 규칙이 Prometheus의 값 없음을 보고 오탐하지 않는 이유는 값이 없을 때 알리는 규칙의 `for`가 모두 2분 이상이라 수집 주기(최대 1분)를 넘기 때문이다. 이 전제는 시험으로 강제하지 않으니 `for`가 짧은 규칙을 값 없음 알림으로 추가하지 않는다.
- **nginx를 조심한다**: 설정을 잘못 고치면 다음 배포에서 nginx가 못 뜬다(전에는 배포가 설정을 읽지 않아 반영되지 않았다). 사전 점검(`preflight`)은 nginx 설정을 검사하지 않는다. 대신 CI의 `NginxConfigCheckIT`가 저장소의 설정을 진짜 nginx로 `nginx -t` 한다(아래 "설정 오류를 배포 전에 막는 방법"). 속도 제한이나 로그 같은 동작까지 보려면 서버에 가져가기 전에 로컬에서 `ops/nginx/test/verify.sh`를 돌린다(CI는 이것을 돌리지 않는다). nginx를 다시 만들 때 요청이 잠깐 끊긴다. 로컬에서 한 번씩 잰 값이고 서버 값이 아니다: nginx만 다시 만들 때 요청 420건 중 6건 실패, 가장 긴 연속 실패 약 0.34초. 다른 서비스와 한꺼번에 다시 만들 때(아래 첫 배포) 426건 중 23건, 약 1.33초.
- **이 변경을 처음 배포할 때**는 서비스에 라벨이 처음 생기므로 prometheus, grafana, blackbox, nginx가 모두 한 번 다시 만들어진다(로컬에서 라벨 없는 옛 compose에서 새 compose로 바꿔 확인했다. backup과 certbot-renew는 같은 원리이나 직접 확인하지 않았다). Prometheus와 Grafana가 잠깐 멈추고 nginx가 위처럼 끊긴다.
- **배포 중 롤백은 설정 파일도 되돌린다**(#61). 서버 파일을 이전 버전의 커밋으로 맞추고 해시를 다시 계산해서 올리므로 바뀐 설정을 마운트한 서비스가 다시 만들어진다(가짜 docker로 시험함. 서버에서 일부러 실패시켜 본 적은 없다). 배포가 성공한 뒤에 설정 문제를 찾았다면 `docs/runbook.md`의 "설정 변경이 장애를 냈을 때"를 따른다.
- 서버에서 손으로 `docker compose up -d`를 쓰면 해시 환경변수가 없어 라벨이 빈 값이 되므로, 다음 배포에서 그 서비스들이 한 번 더 다시 만들어진다(같은 원리이고 직접 시험하지는 않았다). 설정 반영이 목적이면 손으로 하지 말고 배포한다.

### 설정 오류를 배포 전에 막는 방법 (#75)
설정을 잘못 고치면 다음 배포에서 nginx가 못 뜬다. 막을 수 있는 자리를 조사했고 지금은 CI만 한다.

| 방법 | 보는 것 | 상태 | 이유 |
|---|---|---|---|
| CI에서 `nginx -t`(`NginxConfigCheckIT`) | 저장소의 nginx 설정과 환경변수 기본값 | **한다** | `./gradlew build`가 이미 Docker를 쓰는 시험을 돌려서 CI 단계가 늘지 않는다. PR에서 걸리므로 머지 전에 고친다 |
| 사전 점검에서 `nginx -t` | 서버 `.env`와 인증서 볼륨까지 | 하지 않는다 | 사전 점검은 서버에 아무것도 만들지 않는 읽기 전용이고, 시험(`PreflightScriptTest`)이 docker의 `run`, `exec` 같은 명령을 부르면 실패하게 막는다. `nginx -t`는 컨테이너를 띄워야 한다 |
| 사전 점검에서 `.env` 값을 정적으로 확인(예: `AOP_VERIFY`가 on, optional, off인지) | 서버 `.env`의 값 | 하지 않는다(가능하다) | 읽기 전용 규칙과 충돌하지 않지만 값 하나를 위한 점검이다. 그런 오류가 실제로 나면 넣는다 |
| `deploy.sh`가 nginx를 바꾸기 직전에 새 설정으로 `nginx -t`를 일회용 컨테이너로 돌림 | 서버 `.env`와 인증서 볼륨까지 | 하지 않는다 | 가장 강하지만 일회용 컨테이너를 하나 더 띄운다. #61에서는 대신 교체 뒤 **nginx가 healthy가 될 때까지 기다리고 아니면 롤백**하게 했다(nginx는 설정 오류면 뜨지 않아 같은 오류를 잡는다). 잠깐 끊기는 것은 감수한다 |

- **왜 `verify.sh`를 CI에 넣지 않았나**: 고정 IP 네트워크, 호스트 포트, 가짜 api 2개, 호스트 openssl이 필요한 무거운 시험이다. 지금 필요한 것은 "설정이 읽히는가"뿐이라 `NginxConfigCheckIT` 하나로 같은 이미지와 마운트에서 `nginx -t`만 돈다. 이미지, 환경변수 기본값, 마운트는 compose의 nginx 서비스에서 읽어서 운영과 어긋나지 않는다.
- **확인한 것**: 저장소 설정을 일부러 망가뜨리면 시험이 실패한다(템플릿 지시어 오타 7건 중 6건, envsubst 필터에서 `AOP_` 제거 7건 모두). `AOP_VERIFY=off`이면 nginx가 CA 파일을 읽지 않아서 CA 파일이 없거나 깨져도 통과한다(의도한 동작이라 시험은 기본값 `on`으로 CA를 확인한다).
- **한계**: 서버 `.env`의 값과 서버의 인증서 파일은 CI가 볼 수 없다. 인증서 감시 스크립트(`/docker-entrypoint.d`)는 시험에서 뺐다. 그런 오류는 배포한 뒤에야 드러나서 `docs/runbook.md`의 "설정 변경이 장애를 냈을 때"로 되돌린다.

## 롤백하기
| 상황 | 방법 |
|---|---|
| 배포 중 확인이 실패했다 | **자동**으로 이전 이미지로 돌아간다(종료 코드 20). 할 일은 원인 조사뿐이다 |
| 배포는 성공했는데 나중에 문제를 발견했다 | deploy 워크플로를 `tag`에 **이전 커밋 해시**를 넣어 실행한다. 빌드를 건너뛰고 그 이미지로 같은 배포를 한다 |
| 사전 점검이 막는데 롤백이 급하다 | 위와 같이 하고 `skip_preflight`를 켠다 |
| GitHub를 쓸 수 없다 | 서버에서 관리 계정으로 **강제 명령 스크립트를 직접** 부른다(서버가 이미 아는 커밋이면 GitHub 없이 설정 파일도 그 커밋으로 돌아간다): `sudo -H -u gyeongjung-deploy env SSH_ORIGINAL_COMMAND='deploy <이전 태그>' /opt/gyeongjung/ops/ssh-deploy.sh ghcr.io/<소유자>`. sshd가 하는 일(`SSH_ORIGINAL_COMMAND` 설정)을 흉내 내는 것이라 워크플로 배포와 **같은 락**을 잡고(다른 배포가 돌고 있으면 11로 거절), 같은 감사 로그(`deploy.log`)에 남고, 환경도 같게 걸러진다. Compose와 `.env`가 배포 사용자 몫이라 그 사용자로 실행한다. `deploy.sh`를 락 없이 직접 부르지 않는다 |
| DB 스키마가 이전 버전과 호환되지 않는다 | 이미지만 되돌려서는 안 된다. `docs/runbook.md`의 복구 절차로 배포 직전 백업을 복원하고 이전 이미지로 시작한다 |

**손으로 롤백하기 전에 저장소 변수 `AUTO_DEPLOY`를 `false`로 바꾼다.** 켜 두면 다음 머지가 main의 끝 커밋을 배포해서, 되돌린 문제가 다시 올라간다. 이 스위치는 배포가 시작될 때 한 번만 읽는다. 이미 빌드 중이거나 줄 서 있는 자동 배포는 막지 못하므로, Actions에서 돌고 있거나 대기 중인 deploy 실행이 있는지 보고 취소한 뒤에 롤백한다. 고친 커밋을 머지할 때 `true`로 돌린다.

이전 태그는 서버의 `docker image ls --filter label=project=gyeongjung`에 남아 있는 것(현재와 직전)이거나 GitHub의 이전 deploy 실행 기록에서 찾는다.

## 롤링 배포와 호환성
api는 복제본 2개를 한 개씩 교체한다. 새 복제본을 먼저 추가하고 모두 healthy가 되면 nginx가 새 주소를 찾을 시간을 둔 뒤 옛 복제본 하나를 내리는 일을 반복한다. 롤백은 같은 스크립트를 이전 설정으로 다시 실행하는 것이다.
- 옛 버전과 새 버전이 함께 도는 구간이 있어서 **하위 호환을 지키며 점진적으로** 바꾼다. DB는 expand-contract(`docs/db-migration.md`)이고 `MigrationCompatibilityTest`가 CI에서 파괴적 마이그레이션을 막는다. API는 필드 추가만 하고 제거나 의미 변경은 두 번에 나눈다(이쪽은 자동 검사가 없고 리뷰로 지킨다).
- 헬스체크는 "떴다"만 보증한다. 옛 버전과 섞여야만 나는 오류는 자동으로 못 잡아서 스모크와 알림을 보고 사람이 롤백을 정한다.
- 교체 순간 요청 몇 건이 1~2초 느려질 수 있고(죽은 복제본의 주소로 먼저 연결을 시도), 쓰기 요청(POST) 하나가 실패할 수 있다. 읽기 요청은 nginx가 다시 보낸다. 이때 nginx 로그에 `no live upstreams`가 남아도 실패한 것이 아니므로 접근 로그의 상태 코드로 판단한다. 근거와 측정은 트레이드오프 3.36.
- 블루-그린은 인프라 비용이 두 배라서, 카나리는 복잡성이 커서 쓰지 않는다.

## 메모리와 디스크 예산 (#40)
같은 서버(오라클 A1, 4 OCPU, 메모리 23,975MiB)를 이웃 서비스와 나눠 쓰므로 우리 한도 합이 서버를 압박하지 않는지 숫자로 둔다. 아래 값은 **2026-12-09 서버에서 한 시점에 잰 것**(`free -m`, `df -h /`, `docker system df`, `docker stats --no-stream`)이고, 우리 쪽 한도는 `ComposeMemoryBudgetTest`가 compose와 이 문서의 합계를 맞춰 지킨다.

### 메모리
| 구분 | 컨테이너(한도 MiB) | 한도 합 | 서버 대비 | 잰 시점의 사용량 합 |
|---|---|---|---|---|
| **우리 12개**(항상 도는 것) | mysql 1,024, worker 1,024, api 512 × 2, grafana 768, prometheus 512, backup 256, certbot-renew 256, nginx 64, node-exporter 64, blackbox 64, slowlog-rotate 32 | **5,088MiB** | 21.2% | 약 1,071MiB(slowlog-rotate와 api는 측정 전) |
| 이웃 5개 | 앱 1,024, 데이터베이스 2,048, redis 512, Grafana 512, Prometheus 512 | 4,608MiB | 19.2% | 약 1,281MiB |
| **합계** | | **9,696MiB** | **40.4%** | 약 2,352MiB |

- **서버 메모리의 80% 이내다.** 80% 기준선은 19,180MiB이고 한도 합은 그 약 51%다. 남은 여유는 9,484MiB이다. 배포 때는 api가 하나 더 떠서 잠시 10,208MiB(42.6%)가 된다.
- **필요할 때만 도는 서비스**는 합계에 넣지 않는다: `certbot`(첫 발급, 256MiB), 복구 리허설의 `drill-mysql`(1,024MiB, 실제로 약 640MiB 사용)과 `flyway`(256MiB). 리허설 중에는 합계가 최대 10,976MiB(45.8%)가 되어도 80% 안이다. `flyway`는 한도가 없던 것을 이번에 256MiB로 두었다(로컬에서 128MiB 한도로도 마이그레이션 1건이 성공했고 그 2배로 잡음, 마이그레이션이 많아지면 다시 잰다).
- **우리 예산은 6GiB(6,144MiB)** 다(설계 3.43). 지금 5,088MiB라서 1,056MiB가 남고, 배포 중에는 5,600MiB까지 쓴다. api를 3개로 늘리면 배포 중에 6,112MiB가 되어 거의 다 찬다.
- **스왑은 2GiB 있다**(2026-12-15 확인, `vm.swappiness=10`). 2026-12-09에는 없었고 그 사이 서버에 만들어져 있었다(누가 언제 만들었는지는 확인하지 못했다). 한도 합이 서버의 40%라서 평소에는 쓰이지 않는다(확인 때 44KiB 사용). 우리 컨테이너는 `memswap_limit`을 정하지 않아 각자 메모리 한도만큼 스왑을 더 쓸 수 있다(Docker 기본값, 로컬에서 확인). 한도에 닿으면 바로 죽는 대신 느려질 수 있으니 막을지는 따로 정한다. `free`의 `free`가 작아 보이는 것(447MiB)은 디스크 캐시가 쓰는 것이고 실제 여유는 `available` 20,654MiB다.
- 사용량은 한 시점 값이다. 한도를 정하는 근거(최고 사용량)는 설계 3.43이다.

### 디스크
서버 디스크는 45G이고 26G를 쓴다(58%, 여유 19G). 이웃 서비스까지 합친 Docker 사용량은 이미지 15.4GB(그중 9.96GB는 회수 가능으로 표시되지만 이웃 이미지가 섞여 있어 우리 몫은 확인하지 못했다), 볼륨 약 819MB, 빌드 캐시 약 89MB다.

| 우리 쪽 항목 | 상한 | 근거 |
|---|---|---|
| Prometheus 데이터 | 1GB(15일과 1GB 중 먼저) | `docker-compose.yml`의 `--storage.tsdb.retention.*` |
| 앱 로그(worker 볼륨) | 1GB(14일) | `application.yml`의 `total-size-cap` |
| Docker 컨테이너 로그 | 컨테이너당 30MB(10MB x 3개), 컨테이너 12개로 최대 약 360MB | `x-logging` |
| MySQL 슬로우 로그 | 회전 기준 20MB x 파일 3개와 14일(목표 약 60MB, 보장된 상한은 아님) | `slowlog-rotate`(`SLOWLOG_*`). 확인 주기(5분) 사이에 자란 만큼과 복사하는 동안의 임시 파일이 더해진다. MySQL에는 크기 제한이 없어 밖에서 회전시킨다(#72) |
| 서버 안 백업 | 14일과 합계 2GB 중 먼저. 2GB 때문에 지울 때는 최신 4개를 남기고, 만 15일이 된 것은(`find -mtime +14`) 개수와 상관없이 지움 | `BACKUP_RETENTION_DAYS`와 `backup.sh`의 `BACKUP_MAX_TOTAL_BYTES`(#110). 덤프 하나가 0.72MB이고 하루 약 155KB씩 커진다(2026-12-23). 이대로면 약 7개월 뒤부터 2GB에 먼저 닿아 보관이 14일보다 짧아진다(추정) |
| 우리 이미지 | 서버와 백업 이미지 각 최신 2개, 약 2.6GB | `ops/prune-images.sh`. 크기는 이슈 기록 기준(서버 약 442MB, 백업 약 880MB) |
| MySQL, Grafana 데이터 | **상한 없음** | 데이터가 늘면 `disk-low` 알림(여유 15% 미만, 45G 기준 약 6.7GB)과 월 점검으로 본다 |

상한이 있는 항목의 합은 약 7.0GB로 여유 19G 안이다. 상한이 없는 항목(MySQL, Grafana)이 커지는 것은 `disk-low`와 월 점검(`docs/runbook.md`)이 잡는다. 이웃 서비스의 이미지와 볼륨은 건드리지 않는다.

## 이미지와 디스크
- 배포가 성공하면 우리 이미지의 오래된 태그를 정리한다. 저장소마다 최신 2개(현재와 롤백용 직전)와 컨테이너가 쓰는 이미지는 남긴다. 롤백에 실패한 이미지는 남긴다(조사용).
- 배포마다 백업이 2~3개 늘어난다(배포 직전 백업, 다시 만든 backup 컨테이너의 시작 백업). 서버 안 보관은 14일이고 합계 2GB를 넘으면 오래된 것부터 지운다.
- 디스크가 부족하면 `docs/runbook.md`의 `disk-low`를 따른다.

### 이미지 취약점 스캔 (#85)
- CI의 `docker-build`가 이미지를 만든 뒤 Trivy로 스캔하고 **수정 버전이 있는 HIGH 이상**이 있으면 실패한다. `ci.yml`의 `ignore-unfixed`로 수정 버전이 없는 취약점은 막지 않는다.
- 베이스 이미지(`eclipse-temurin:25-jre`)의 갱신이 늦으면 어느 날 갑자기 스캔이 실패한다. 2026-12-09에 glibc `CVE-2026-136270`(수정판 `2.43-2ubuntu2.8`이 나왔는데 베이스는 `.7`)으로 모든 PR의 `docker-build`가 실패했다. 코드 변경 없이 같은 Dockerfile이 통과하다가 실패하는 것이 신호다.
- 그래서 최종 이미지 단계에서 `apt-get upgrade`로 보안 수정을 직접 받는다(`DockerfileSecurityUpdateTest`가 지킨다). 베이스 이미지가 따라잡으면 올릴 것이 없어 아무 일도 하지 않는다.
- **비용**: 업그레이드가 새 레이어로 쌓여 이미지가 약 100MB 커진다(로컬 arm64 측정, 603MB에서 704MB). glibc 4개만 올리면 63MB(666MB)였고, 전체를 올려서 같은 종류의 실패가 다른 패키지에서 반복되는 것을 막는 쪽을 골랐다. 서버는 우리 이미지를 최신 2개씩 남기므로 디스크는 약 200MB, 이미지를 받을 때마다 약 100MB가 는다(계산한 값이고 서버에서 재지 않았다).
- **한계**: 빌드할 때마다 그날의 최신 패키지를 받아 같은 커밋도 이미지 내용이 달라질 수 있다(재현 가능한 빌드가 아니다). 수정 버전이 없는 취약점은 이 방법으로 고쳐지지 않고 스캔도 막지 않는다.
- **스캔이 실패하면**: 이미지 취약점 스캔 단계 로그의 표(패키지, 취약점, 설치 버전, 수정 버전)를 본다. 수정 버전이 있으면 이 단계가 올리므로 보통 다시 돌리면 통과한다. 올린 뒤에도 실패하면 Ubuntu 저장소에도 수정판이 아직 없는 것이므로 그때 판단한다(`.trivyignore`는 만들지 않았다).

## 서버 밖 백업 (14일)
호스트가 사라지면 서버 안 백업도 함께 사라지므로 백업마다 서버 밖으로 복사한다(`OFFSITE_URL`).
- 오라클 오브젝트 스토리지에 **새 비공개 버킷**을 만들고, 그 버킷에만 올릴 수 있는 **업로드 전용 키**를 쓴다. 다른 서비스가 쓰는 기존 버킷은 쓰지 않는다.
- 버킷의 수명 주기 규칙으로 **14일이 지난 객체를 자동 삭제**한다. 30일이면 약 1년 반 뒤 무료 한도 10GB에 닿을 것으로 추정해 2026-12-23에 줄였다(#110). 규칙 이름은 `delete-after-30-days` 그대로다.
- **약 2주보다 오래된 시점으로는 복구할 수 없다.** 서버 안은 만 15일이 되면, 버킷은 14일이 지나면 지운다. 지우는 시점이 조금 늦을 수 있으니 실제로 남은 파일을 먼저 확인한다.
- 만들기 전에 콘솔에서 무료 한도(저장 용량, 월 요청 수)를 직접 확인하고 무료 범위 안에서만 쓴다.
- 서버 `.env`에 `OFFSITE_URL`과 `RCLONE_CONFIG_OFFSITE_*`를 채운다(`.env.example`의 주석 참고). 이 값이 비어 있으면 서버 안 백업만 한다. **서울 API 실수집은 서버 밖 백업이 켜진 뒤에** 켠다.
- 확인된 항목(2026-11-29 서버에서 실제로 올려 봄): `OFFSITE_URL=offsite:<버킷>`, `RCLONE_CONFIG_OFFSITE_TYPE=s3`, `_PROVIDER=Other`, `_ENDPOINT=https://<네임스페이스>.compat.objectstorage.ap-seoul-1.oraclecloud.com`, `_ACCESS_KEY_ID`, `_SECRET_ACCESS_KEY`. `backup.sh`가 `RCLONE_S3_NO_CHECK_BUCKET=true`를 직접 켜므로 `.env`에는 적지 않는다(업로드 전용 키는 버킷 확인과 생성이 거부된다). backup 서비스에 전달되는 `RCLONE_CONFIG_OFFSITE_*`는 TYPE, PROVIDER, ENDPOINT, ACCESS_KEY_ID, SECRET_ACCESS_KEY 다섯 개뿐이다(`docker-compose.yml`, `.env.example`과 어긋나면 시험이 실패한다). `REGION`은 전달되지 않지만 정기 백업 3번(2026-11-29~30)의 서버 밖 복사가 모두 성공했다. 이 문서에 `REGION`이 확인된 항목으로 적혀 있었는데, 시험을 독립 컨테이너에 `.env`의 변수를 전부 넘겨서 해서 실제 경로와 달랐기 때문이다.
- **값을 넣은 뒤 한 번 시험한다.** 배포 사용자 권한으로 백업 이미지와 같은 버전의 `rclone/rclone` 컨테이너에 backup 서비스가 받는 `RCLONE_CONFIG_OFFSITE_*` 다섯 개(`.env`에 다른 항목이 있어도 backup은 받지 못하므로 실제 경로와 같게 한다)와 `RCLONE_S3_NO_CHECK_BUCKET=true`만 넘겨서(이 옵션은 `backup.sh`가 켜 주는 것이라 독립 컨테이너에는 직접 줘야 한다. 없으면 업로드 전용 키가 거부되는 버킷 확인과 생성 경로를 탄다) ① 파일 올리기가 되고 ② 같은 키로 읽기, 덮어쓰기, 삭제가 **거부되고** ③ 로그인 없이 버킷 주소로 접근하면 404인지 본다. 오라클은 권한이 없는 요청을 "버킷 없음(404)"으로 가려서 거부와 없음이 구분되지 않는다. 올린 시험 파일은 업로드 전용 키로 지울 수 없어서 14일 규칙이 지울 때까지 남는다.
- **이 키로는 서버 밖 백업을 내려받아 복원해 볼 수 없다.** 복원 리허설은 서버 안의 최신 백업으로 한다. 서버 밖에서 내려받는 복원은 관리자 계정으로 따로 해 본다.
- 첫 배포에서는 `backup` 서비스가 worker가 DB 스키마를 만들기 전에 한 번 돌아서 테이블이 없다. 그런 백업은 파일을 만들지 않고 로그(`백업할 테이블이 없어 건너뜀`)만 남기고 0으로 끝난다. 성공 시각 지표는 갱신되지 않는다. 지표가 한 번도 없던 새 환경에서는 건너뛴 지 5분 뒤에 "백업 지표가 없습니다" 알림(`backup-stale`)이 울리고 다음 정기 백업(최대 6시간)까지 이어진다. 정상 동작이고, worker가 스키마를 만든 뒤 수동 백업(`docker compose -p gyeongjung exec -T backup /ops/backup/backup.sh`)을 하면 몇 분 안에 해소된다(아래 첫 배포 점검표 4번). 지금 운영 서버는 지표가 이미 있어서 해당되지 않는다.
- 월 점검에서 14일보다 오래된 파일이 없는지와 익명 접근이 거부되는지 본다.
- **백업 한 번의 시간 상한은 `BACKUP_TIMEOUT_SECONDS`(기본 1800초)다.** `mysqldump`나 서버 밖 복사가 멈추면 이 시간 뒤에 백업과 그 자식 프로세스를 끝내고 다음 일정에 다시 시도한다(상한이 없으면 루프가 그 자리에 머물러 다음 백업이 시작되지 못했다). 지금 백업은 몇 초이고, 2026-12-03 설정만 바뀐 배포 전체(백업 포함)가 20초에 끝났다. 상한에 걸리면 backup 로그에 `시간 상한`이 남는다. DB가 커져 백업이 오래 걸리면 올린다.

## 키 교체와 해지
- 교체: 새 키 쌍을 만들고, 서버의 `authorized_keys`에 새 줄을 추가하고, GitHub 비밀 `DEPLOY_SSH_KEY`를 바꾸고, 배포가 되는지 확인한 뒤 옛 줄을 지운다.
- 의심되면 서버의 `authorized_keys`에서 그 줄을 지우는 것이 가장 빠르다. 이 키는 배포와 점검 말고는 할 수 있는 일이 없지만, 지워서 손해 볼 것이 없다.
- 호스트 키가 바뀌었다는 경고(`REMOTE HOST IDENTIFICATION HAS CHANGED`, 종료 코드 255)가 뜨면 서버가 다시 설치됐거나 중간에 누가 끼어든 것이다. 이유를 확인하기 전에는 `DEPLOY_KNOWN_HOSTS`를 바꾸지 않는다.

## 시크릿 교체 (#40)
시크릿이 유출됐을 때(채팅, 로그, 화면에 보인 것 포함), 사람이 바뀔 때, 주기적으로 바꿀 때 쓰는 순서다. 값은 채팅, 저장소, 문서에 쓰지 않고 이름과 위치만 쓴다.

**원칙**
- **새것을 먼저 만들고 확인한 뒤 옛것을 지운다.** 반대로 하면 그 사이에 서비스나 알림이 끊긴다. 유출이 확실하면 예외로 옛것을 먼저 무효화하고 공백을 감수한다.
- 서버 `.env`는 배포 사용자 소유에 권한 600이라 `ubuntu`로는 읽지도 고치지도 못한다. 배포 사용자 권한으로 고친다(바로 아래 "`.env`에 값을 넣는 방법"). 컨테이너의 환경변수는 만들 때 정해지므로 `.env`를 고친 뒤 그 서비스를 다시 만든다. 이미지가 고정인 서비스(mysql, grafana, certbot-renew 등)는 `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung up -d <서비스>`로 된다. 손으로 `up -d`를 쓰면 설정 해시 환경변수가 없어 다음 배포에서 그 서비스가 한 번 더 다시 만들어진다(위 "설정 파일만 바뀐 배포").
- **`.env`에 값을 넣는 방법**: 서버에는 `nano`가 없다(2026-12-17 확인). 값이 화면과 명령 기록에 남지 않게 입력받아 파일 끝에 덧붙인다(같은 날 서버에서 `SEOUL_KEY`를 이렇게 넣었다):
  ```
  sudo -H -u gyeongjung-deploy grep -c '^<이름>=' /opt/gyeongjung/.env
  read -rsp '값: ' V; echo
  [ -n "$V" ] && printf "<이름>='%s'\n" "$V" | sudo -u gyeongjung-deploy tee -a /opt/gyeongjung/.env > /dev/null; unset V
  sudo -H -u gyeongjung-deploy grep -c "^<이름>='..*'" /opt/gyeongjung/.env
  ```
  첫 줄은 그 이름의 줄 수, 마지막 줄은 따옴표 안에 값이 든 줄 수이고 값은 출력되지 않는다. 입력이 비었으면(붙여넣기 실패 등) `[ -n "$V" ]`가 덧붙이기를 막는다. 마지막 줄을 `^<이름>=.`로 세면 빈 값도 `''` 두 글자라서 1이 나오므로 따옴표 안을 본다. **값은 작은따옴표로 감싼다.** 따옴표가 없거나 큰따옴표면 compose가 값의 `$`를 변수로 바꿔서 `Alpha$X`가 `Alpha`로 잘린다(로컬에서 확인). 값 안에 `'`가 있으면 `\'`로 쓴다(로컬에서 `'it\'s'`가 `it's`로 읽힘). 백슬래시가 든 값의 처리는 확인하지 않았다. **`tee`의 `-a`가 빠지면 파일 전체를 덮어쓴다.** `tee -a`는 기존 파일에 덧붙여서 소유자와 권한(600)이 그대로다. 이미 있는 이름에 덧붙이면 같은 이름이 두 줄이 되는데, 로컬 compose 5.1.1에서는 마지막 줄이 쓰였다(2026-12-17 확인, 서버의 compose 버전으로는 확인하지 않았다). 그래서 값을 바꿀 때도 덧붙이면 되지만, 줄이 쌓이면 헷갈리므로 첫 줄의 결과가 1이 넘으면 정리한다(정리 방법은 아직 서버에서 정하지 않았다).
- **worker와 backup은 이미지를 지정하지 않고 손으로 `up -d` 하지 않는다.** `APP_IMAGE`, `BACKUP_IMAGE`가 없으면 compose가 서버에서 빌드하고, `--no-build`를 붙여도 "No such image"로 멈춘다(로컬에서 확인, E-058). 지금 도는 이미지를 그대로 지정해서 다시 만든다:
  ```
  APP=$(sudo -H -u gyeongjung-deploy docker inspect -f '{{.Config.Image}}' $(sudo -H -u gyeongjung-deploy docker compose -p gyeongjung ps -a -q worker))
  BAK=$(sudo -H -u gyeongjung-deploy docker inspect -f '{{.Config.Image}}' $(sudo -H -u gyeongjung-deploy docker compose -p gyeongjung ps -a -q backup))
  echo "$APP $BAK"
  sudo -H -u gyeongjung-deploy env APP_IMAGE="$APP" BACKUP_IMAGE="$BAK" docker compose -p gyeongjung up -d --no-build <서비스...>
  ```
  `echo`가 둘 다 `ghcr.io/…:<커밋>` 꼴로 보여야 다음 줄로 간다. 비어 있으면 그 컨테이너가 없는 것이고, 그대로 진행하면 기본 이미지 이름으로 가서 실패한다. `ps`에 `-a`를 붙여야 멈춘 컨테이너도 찾는다(로컬에서 확인). backup이 없어졌으면 `docs/runbook.md`의 "백업이 12시간 넘게 성공하지 않음"처럼 worker 이미지의 태그로 정한다.
  지정한 이미지 그대로 빌드 없이 다시 만들어지고 바뀐 `.env` 값이 들어간다(2026-12-17 로컬 임시 compose 프로젝트로 확인, 서버에서는 실행해 본 적 없다). worker와 backup에 의존하는 서비스는 없어서 다른 서비스는 건드리지 않는다. deploy 워크플로를 지금 도는 커밋으로 실행해도 다시 만들어지지만, 배포 직전 백업이 **기존** backup 컨테이너로 돌아서 DB 비밀번호를 바꾼 뒤에는 그 백업이 실패해 배포가 멈춘다(종료 코드 10).
- **환경변수만 바꾸면 반영되지 않는 것이 있다**(2026-12-09 로컬에서 Grafana 13.0.2와 MySQL 8.4로 확인). 아래 DB와 Grafana가 그렇다. 순서대로 하지 않으면 `.env`만 새 값이고 실제 비밀번호는 옛 값인 어긋남이 생긴다.
- 교체한 뒤에는 새 값이 통하는지와 옛 값이 더는 안 통하는지를 둘 다 본다.

### DB 비밀번호 (`DB_USERNAME`, `DB_PASSWORD`)
`MYSQL_PASSWORD`는 MySQL을 **처음 초기화할 때만** 쓰인다. `.env`만 바꿔 다시 시작하면 새 비밀번호는 거절되고 옛 비밀번호가 그대로 통한다(로컬 확인). root 비밀번호는 무작위(`MYSQL_RANDOM_ROOT_PASSWORD`)라 아무도 모르고, 앱 계정이 `ALTER USER USER()`로 자기 비밀번호를 바꾼다(로컬 확인).
1. 서버에서 앱 계정으로 접속해 바꾼다. 비밀번호를 프롬프트에 입력하므로 명령 기록에 값이 남지 않는다:
   ```
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung'
   ALTER USER USER() IDENTIFIED BY '<새 비밀번호>';
   ```
2. 이어서 `.env`의 `DB_PASSWORD`를 같은 값으로 고친다.
3. 그것을 쓰는 서비스를 다시 만든다. 위 원칙의 `APP`, `BAK`을 구한 뒤 `sudo -H -u gyeongjung-deploy env APP_IMAGE="$APP" BACKUP_IMAGE="$BAK" docker compose -p gyeongjung up -d --no-build mysql worker backup`. mysql도 환경변수 값이 바뀌어 다시 만들어지고 데이터 볼륨은 그대로이며 DB가 잠깐 멈춘다.
- 1번과 3번 사이에 worker의 새 DB 연결이 실패할 수 있으니 몇 분 안에 연달아 한다.
- 확인: worker의 `/actuator/health`가 UP이고 `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T backup /ops/backup/backup.sh`가 성공한다. 옛 비밀번호로 접속이 거절되는지도 본다.

### Grafana 관리자 비밀번호 (`GRAFANA_ADMIN_PASSWORD`)
`GF_SECURITY_ADMIN_PASSWORD`는 Grafana가 **처음 만들어질 때만** 쓰인다. `.env`만 바꿔 다시 시작하면 새 비밀번호는 401이고 옛 비밀번호가 그대로 통한다(로컬 확인). `grafana cli admin reset-admin-password`로 바꾸면 새 값만 통한다(로컬 확인, 출력은 비어 있다).
1. 아래를 실행하고 새 비밀번호를 입력한다. 화면에 보이지 않고, 명령 줄이 아니라 표준 입력으로 넘겨서 쉘 기록과 프로세스 목록에 남지 않는다(Grafana 13.0.2 로컬에서 확인).
   ```
   read -rs NEW_PW
   printf '%s' "$NEW_PW" | sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T grafana grafana cli admin reset-admin-password --password-from-stdin
   unset NEW_PW
   ```
2. `.env`의 `GRAFANA_ADMIN_PASSWORD`를 같은 값으로 고친다(새로 만들 때를 위해서이고 실제 비밀번호는 위 1번이 바꾼다). 다시 만들 때는 `up -d grafana`.
- 확인: SSH 터널로 접속해 새 비밀번호로 로그인되고 옛 비밀번호가 거절된다.

### Discord 웹훅 (`DISCORD_WEBHOOK_URL`)
Grafana(시작할 때 `$__env{DISCORD_WEBHOOK_URL}`), backup, certbot-renew, worker(운영 알림, #10)가 컨테이너를 만들 때의 환경변수로 읽는다.
1. Discord 채널 설정의 연동에서 새 웹훅을 만든다.
2. `.env`의 `DISCORD_WEBHOOK_URL`을 새 주소로 고친다.
3. 위 원칙의 `BAK`을 구한 뒤 `sudo -H -u gyeongjung-deploy env BACKUP_IMAGE="$BAK" docker compose -p gyeongjung up -d --no-build grafana backup certbot-renew`.
   이어서 위 원칙의 `APP`을 구한 뒤 `sudo -H -u gyeongjung-deploy env APP_IMAGE="$APP" docker compose -p gyeongjung up -d --no-build worker`.
4. 확인: `docs/runbook.md`의 "서버의 Grafana에 접속하고 웹훅을 시험한다"로 새 웹훅에 메시지가 도착하는지 본다.
   worker는 시험 메시지를 보내지 않고 값이 들어갔는지만 본다(값은 출력하지 않는다).
   `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec worker bash -c 'test -n "$DISCORD_WEBHOOK_URL" && echo 있음 || echo 없음'`
5. Discord에서 옛 웹훅을 삭제한다.
- 유출이 의심되면(웹훅 주소가 있으면 누구나 그 채널에 글을 쓸 수 있다) **먼저 Discord에서 그 웹훅을 삭제**하고 새것을 연결한다. 그 사이에는 알림이 오지 않는다.

### Cloudflare API 토큰 (`CLOUDFLARE_CREDENTIALS_FILE`)
서버 인증서 갱신용이고 이 존의 DNS 편집 권한만 있다(IP 제한은 걸지 않았다: 서버 IP가 바뀌면 갱신이 실패하므로). 파일은 배포 사용자 소유에 권한 600이고 경로는 `.env`의 이 변수에 있다. DNS 레코드를 바꿀 수 있어서 **유출되면 가장 위험한 시크릿**이다. 유출이 의심되면 Cloudflare에서 그 토큰을 **먼저 삭제**한다.
1. Cloudflare에서 이 존의 DNS 편집 권한만 가진 새 토큰을 만든다.
2. **같은 파일에 덮어쓴다.** 값이 명령 기록에 남지 않게 입력받아서 쓴다:
   ```
   read -rsp '새 토큰: ' T; echo
   printf 'dns_cloudflare_api_token = %s\n' "$T" | sudo -u gyeongjung-deploy tee <토큰 파일 경로> > /dev/null; unset T
   ```
   `tee`는 기존 파일에 덮어써서 소유자와 권한이 유지된다. 파일을 `mv`나 `install`로 바꿔치기하지 않는다. 단일 파일 마운트는 덮어쓰기는 반영되지만 바꿔치기하면 로컬(Docker Desktop)에서 컨테이너 안의 파일이 사라졌다(재시작하면 복구). Linux 서버에서 바꿔치기가 어떻게 되는지는 확인하지 않았다.
3. `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung restart certbot-renew`.
4. 확인: `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T certbot-renew certbot renew --dry-run`이 "all simulated renewals succeeded"로 끝난다.
5. Cloudflare에서 옛 토큰을 삭제한다.

### 서버 밖 백업 키 (`RCLONE_CONFIG_OFFSITE_ACCESS_KEY_ID`, `RCLONE_CONFIG_OFFSITE_SECRET_ACCESS_KEY`)
오라클 오브젝트 스토리지의 업로드 전용 키다(위 "서버 밖 백업"). 업로드만 되므로 유출돼도 백업을 읽거나 지우지는 못하지만 저장 용량과 요청 요금이 쓰일 수 있어 의심되면 바로 지운다.
1. 오라클 콘솔에서 같은 사용자의 새 S3 호환 키를 만든다(같은 업로드 전용 정책이 적용된 사용자).
2. `.env`의 두 값을 새 값으로 고친다.
3. 위 원칙의 `BAK`을 구한 뒤 `sudo -H -u gyeongjung-deploy env BACKUP_IMAGE="$BAK" docker compose -p gyeongjung up -d --no-build backup`.
4. 확인: 위 "서버 밖 백업"의 "값을 넣은 뒤 한 번 시험한다"(올리기 되고, 읽기, 덮어쓰기, 삭제는 거부되고, 로그인 없이 접근하면 404)를 한다.
5. 오라클 콘솔에서 옛 키를 삭제한다.
- 한 사용자가 가질 수 있는 키 개수 제한은 확인하지 못했다. 새 키를 못 만들면 옛 키를 먼저 지워야 하고 그 사이에는 서버 안 백업만 된다.

### 서울 API 키 (`SEOUL_KEY`)
worker가 실시간 소스(`seoul.source=live`, 운영 설정)일 때만 읽는다. 키가 없거나 비면 worker가 뜨지 못한다(`docs/runbook.md`의 "종료 코드 20의 원인 찾기"). 개발과 운영이 같은 키이고 하루 1,000회 한도라 로컬 `.env`에는 넣지 않는다.
1. 서울 열린데이터광장에서 새 키를 받는다. 재발급하면 옛 키가 바로 무효가 되는지는 확인하지 않았다.
2. `.env`의 `SEOUL_KEY`를 새 값으로 고친다(위 "`.env`에 값을 넣는 방법"으로 덧붙이면 마지막 줄이 쓰인다).
3. 위 원칙의 `APP`을 구한 뒤 `sudo -H -u gyeongjung-deploy env APP_IMAGE="$APP" docker compose -p gyeongjung up -d --no-build worker`.
4. 확인: worker가 `healthy`가 된다. 키가 서울에서 통하는지는 운행 시간(05:00~01:00)에 worker 로그로 본다.
   `sudo -H -u gyeongjung-deploy docker compose -p gyeongjung logs --since 10m worker | grep -E '수집: 받음|서울 위치'`
   - `수집: 받음 N, 저장 N, 버린 행 N`이 보이면 키가 통한다.
   - `서울 위치를 받지 못했다 (API_ERROR)`가 보이면 함께 나오는 예외 줄의 `서울 위치 API 오류 <코드>`로 원인을 본다. 키가 틀리면 서울이 오류 코드를 준다.
   - 운행 시간 밖에는 서울을 부르지 않아서 아무 줄도 나오지 않는다.

### 특일 API 키 (`HOLIDAY_KEY`)
worker가 공휴일을 받을 때 쓴다(`holiday.batch.enabled=true`, 운영 설정). 키가 없거나 비면 worker가 뜨지 못한다(`docs/runbook.md`의 "종료 코드 20의 원인 찾기"). **이 배치가 처음 들어가는 배포 전에 서버 `.env`에 넣는다.** 그때는 2번까지만 하고, 배포한 뒤 4번의 로그 명령을 `--since "$since"` 없이 실행한다. 새로 만든 컨테이너라 이전 로그가 섞이지 않는다. 아래 전체는 키를 바꿀 때의 순서다.
1. 공공데이터포털(data.go.kr)의 활용신청 현황에서 "한국천문연구원_특일 정보"의 인증키(Decoding)를 확인하거나 다시 받는다.
2. `.env`의 `HOLIDAY_KEY`를 새 값으로 고친다(위 "`.env`에 값을 넣는 방법").
3. 위 "서울 API 키"의 3번 명령으로 worker를 다시 만든다.
4. 확인: worker가 `healthy`여도 키가 통하는지는 알 수 없다. 공휴일은 마지막 성공에서 7일이 지나야 다시 받아서, 바로 확인하려면 기록을 지우고 worker를 다시 시작한다. 지워도 저장된 공휴일은 남는다.
   ```
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "delete from schedule_batch where name = 'holiday';"
   since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung restart worker
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung logs -f --since "$since" worker | grep --line-buffered 공휴일
   ```
   마지막 명령은 재시작 직전부터의 로그를 보여 주고 새 로그를 기다린다. `공휴일 N건을 받아 저장했다`가 나오면 키가 통한 것이고, `공휴일 갱신 실패`가 나오면 이어지는 예외를 전체 로그에서 본다. 나오면 Ctrl+C로 멈춘다.

### KRIC API 키 (`KRIC_KEY`)
worker가 열차 시간표를 받을 때 쓴다(`timetable.batch.enabled=true`, 운영 설정). 키가 없거나 비면 worker가 뜨지 못한다(`docs/runbook.md`의 "종료 코드 20의 원인 찾기"). **이 배치가 처음 들어가는 배포 전에 서버 `.env`에 넣는다.** 그때는 2번까지만 하고, 배포한 뒤 4번의 로그 명령을 `--since "$since"` 없이 실행한다. 114번을 1초씩 띄워 부르므로 몇 분 걸린다. 아래 전체는 키를 바꿀 때의 순서다.
1. 레일포털(data.kric.go.kr)에서 Open API 인증키를 확인하거나 다시 받는다.
2. `.env`의 `KRIC_KEY`를 새 값으로 고친다(위 "`.env`에 값을 넣는 방법").
3. 위 "서울 API 키"의 3번 명령으로 worker를 다시 만든다.
4. 확인: worker가 `healthy`여도 키가 통하는지는 알 수 없다. 시간표는 마지막 성공에서 30일이 지나야 다시 받아서, 바로 확인하려면 구리역 평일표의 기록만 지우고 worker를 다시 시작한다. 지워도 저장된 시간표는 남는다.
   ```
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" gyeongjung' <<< "delete from schedule_batch where name = 'timetable:WEEKDAY:K123';"
   since=$(date -u +%Y-%m-%dT%H:%M:%SZ)
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung restart worker
   sudo -H -u gyeongjung-deploy docker compose -p gyeongjung logs -f --since "$since" worker | grep --line-buffered 시간표
   ```
   `시간표 N건을 받아 저장했다`가 나오면 키가 통한 것이고, `시간표 갱신 실패`가 나오면 이어지는 예외를 전체 로그에서 본다. 나오면 Ctrl+C로 멈춘다.

### 그 밖의 시크릿
- **클라이언트 인증서 개인 키(AOP)**: `docs/runbook.md`의 "클라이언트 인증서(Authenticated Origin Pulls)를 켜고 관리한다"의 "교체". 서버에는 개인 키가 없다.
- **배포 SSH 키와 GitHub 비밀(`DEPLOY_SSH_KEY`, `DEPLOY_KNOWN_HOSTS`)**: 위 "키 교체와 해지".
- **배포 결과 알림 웹훅(GitHub 비밀 `DEPLOY_DISCORD_WEBHOOK_URL`)**: 디스코드에서 새 웹훅을 만들고, GitHub 비밀을 새 주소로 바꾸고, 손으로 배포해 알림이 오는지 본 뒤 옛 웹훅을 지운다. 유출이 의심되면 디스코드에서 먼저 지운다(그동안 배포 알림만 오지 않고 배포는 된다).
- **KRIC API 키**: 시간표 배치(계획 2)가 연결되기 전이라 서버에 없다. 연결할 때 `.env`와 `.env.example`에 추가하고 이 절에 교체 순서를 더한다(`OpsDocsTest`가 `.env.example`의 시크릿 이름이 이 절에 없으면 실패한다).
- **계정**(GitHub, Cloudflare, 오라클, Discord, 도메인 업체): 비밀번호와 2단계 인증은 각 업체 화면에서 바꾼다.

## 비용 관리 (#40)
비용 최소가 우선이다. 아래는 2026-12-09에 공식 문서로 확인한 무료 한도와 우리 사용량이다. **콘솔에서만 알 수 있는 값은 "사용자 확인"으로 비워 두었고, 실제 청구서가 이 문서보다 우선한다.**

### 비용표 (월)
| 항목 | 월 예상 | 고정/변동 | 근거와 확인 |
|---|---|---|---|
| **서버**(오라클 A1, 4 OCPU, 24GB, 모각작과 공유) | 0원(실측, 아래 "서버 비용") | 고정 | 문서 기준 무료 범위를 넘는데 0원인 이유는 모름 |
| 도메인 `gyeongjung.dpdns.org` | 0원으로 봄 | 고정(연 1회 갱신) | 만료 2027-12-01, 무료 갱신은 2027-08-03부터(#39 기록) |
| 서버 밖 백업(오브젝트 스토리지) | 0원(실측) | 변동 | 무료 한도 안(아래), 정기 백업 약 60개(14일)와 배포 백업이고 DB가 작음 |
| 트래픽 | 0원 예상 | 변동 | 오라클 송신 월 10TB 무료, Cloudflare Free 요금제, 사용자 약 10명 |
| 컨테이너 레지스트리(ghcr) | 0원 | 변동 | 공식 문서: 컨테이너 이미지 저장과 대역폭은 현재 무료 |
| GitHub Actions | 0원 | 변동 | 공개 저장소의 표준 러너는 무료이고 `ubuntu-24.04-arm`도 그 목록에 있음(공식 문서). 배포 실행의 과금 시간도 0(2026-12-24 확인). 저장소를 비공개로 바꾸면 다시 확인 |
| UptimeRobot, Let's Encrypt, Cloudflare | 0원(무료 플랜) | 고정 | UptimeRobot은 5분 간격(무료 플랜) |
| 스냅샷, 연결 안 된 볼륨, 예약 고정 IP | 0원이어야 함 | 변동 | 월 점검에서 콘솔로 확인(`docs/runbook.md`) |
| **합계** | 0원으로 봄 | | 오라클은 2026-12-23 콘솔에서 0원을 확인했고 월 예산 상한 SG$1 이내 |

### 서버 비용 (가장 큰 항목)
- **실측(2026-12-23 콘솔)**: 비용 분석에서 2026-12-01~23과 2026-09-23~12-23이 모두 SGD 0.00이고, 구독의 현재 청구액은 US$0.00이다. 사용량은 하루쯤 늦게 반영된다.
- 공식 문서(Always Free Resources): "All tenancies get the first 1,500 OCPU hours and 9,000 GB hours per month for free"(VM.Standard.A1.Flex)이고 Always Free 테넌시에서는 2 OCPU와 12GB 상당이다.
- 우리 서버는 4 OCPU와 24GB를 상시 가동한다(메모리 23,975MiB). 30일이면 OCPU 2,880시간, GB 17,280시간이라 **무료 범위를 OCPU 1,380시간, GB 8,280시간 넘는다.**
- 다만 문서에 계정 종류별 차이와 초과분 단가가 없고(`4 OCPU`, `24GB`, `3,000`, `18,000`은 문서에 없었다), 예전부터 쓰던 계정이 옛 조건을 유지하는지 모른다. **그래서 0원인 이유는 확인하지 못했고, A1 사용 시간도 보지 않았다. 조건이 바뀌면 비용이 생길 수 있어 월 점검에서 계속 본다.**

### 예산 알림
- 현재 예산 `free-tier-guard`: 월 SG$1, 경보 규칙 2개(실제 지출 1%, 예측 지출 100%)(설계 3.38, 2026-11-26). 알림일 뿐 지출을 막지 않는다(종량제 계정이라 하드 캡이 없다).
- 이 이슈의 요구는 상한의 50%, 80%, 100%이므로 그 규칙에 맞춰 다시 정한다. **수신 주소는 사용자가 오라클 콘솔에서 직접 입력한다**(예산의 경보 규칙). 설정한 값과 날짜를 여기에 적는다(사용자 확인 전).
- 서버 비용이 생기기 시작하면 SG$1 상한을 바로 넘으므로 그때 상한 자체를 다시 정한다.

### 크레딧
2026-12-23 콘솔의 구독 정보에 크레딧이나 약정 항목이 없었다. 새로 받으면 만료일과 적용 대상(인스턴스, 저장소, 트래픽)을 여기에 적고 만료 30일 전 알림 일정을 등록한다.

### 무료 한도 (2026-12-09 공식 문서)
| 서비스 | 한도 | 우리 사용 |
|---|---|---|
| 오라클 오브젝트 스토리지(종량제 계정) | Standard 10GB, 월 API 요청 50,000건(Always Free 전용 계정은 합쳐서 20GB) | 정기 백업 약 60개(14일)와 배포 백업, DB가 작음 |
| 오라클 A1 | 월 1,500 OCPU시간, 9,000 GB시간(2 OCPU, 12GB 상당) | 4 OCPU, 24GB 상시(위 "서버 비용") |
| 오라클 블록과 부트 볼륨 | 합쳐서 200GB, 볼륨 백업 5개 | 서버 디스크 45GB |
| 오라클 송신 트래픽 | 월 10TB | 사용자 약 10명 |
| GitHub 패키지와 ghcr | 공개 패키지 무료, 컨테이너 레지스트리 저장과 대역폭은 현재 무료(바뀌면 최소 1개월 전 공지) | 공개 이미지 2개 |
| GitHub Actions | 공개 저장소의 표준 러너 무료 | `ubuntu-24.04-arm`(이미지 빌드), `ubuntu-24.04`, `ubuntu-latest`. 모두 표준 러너 |
| Cloudflare Free | Cache Rules 10개, Origin Rules 10개, 속도 제한 규칙 1개(2026-12-02 확인) | Origin Rule 1개 |

### ghcr 오래된 이미지 정리 규칙
- 배포마다 `gyeongjung-server`(약 442MB)와 `gyeongjung-backup`(약 880MB, 서버에 받은 크기) 이미지가 새 태그로 쌓인다. 서버는 직전과 현재 태그만 남기고 지우지만 ghcr에는 정리가 없다. ghcr 저장은 현재 무료라 급하지 않다.
- **규칙(제안, 사용자 승인 전)**: 패키지마다 **최근 10개 태그와 서버가 지금 쓰는 태그, 롤백용 직전 태그는 항상 남기고** 나머지를 월 1회 점검 때 정리한다. 10개는 판단이다(약 10번의 배포를 되돌릴 수 있는 여유).
- 방법: GitHub 웹(프로필의 Packages, 패키지, 버전 삭제) 또는 `gh`. `gh`는 토큰에 `read:packages`와 `delete:packages`가 있어야 하고(`gh auth refresh -h github.com -s read:packages,delete:packages`), 지금 `gh` 토큰에는 `repo`와 `read:org` 등만 있어 목록도 못 본다(403 확인). 목록과 삭제 명령은 범위를 더한 뒤 시험해서 이 문서에 적는다(아직 시험하지 않음).
- 삭제는 되돌릴 수 없고 롤백 태그를 지우면 롤백이 안 되므로 삭제 전에 서버가 쓰는 태그(`sudo -H -u gyeongjung-deploy docker image ls --filter label=project=gyeongjung`)를 확인한다. 한 번 실제로 정리해 보는 것은 사용자 승인 뒤에 한다.

## 첫 배포 점검표
첫 배포(PR을 main에 합친 뒤)에서 확인하고 결과를 #14 이슈에 적는다.

**첫 워크플로 실행은 실제 배포다.** 2026-11-29의 첫 실행은 막히지 않고 끝까지 진행됐다. ghcr 패키지를 서버가 로그인 없이 받을 수 있었기 때문이다(공개 여부는 GitHub의 Packages 화면에서 확인한다). 패키지가 비공개이면 서버의 `preflight`가 이미지 태그 확인에서 종료 코드 12로 막으므로, 그때는 두 패키지를 공개로 바꾼 뒤 같은 커밋 해시를 `tag`에 넣고 다시 실행한다(빌드는 건너뛰고 배포만 한다). 어느 쪽이든 서버 준비(사용자, Compose, `.env`, 배포 키)가 끝난 뒤에만 워크플로를 누른다.
1. `preflight`의 모든 항목이 OK다.
2. 배포 5분 안에 worker `/actuator/health`가 UP이고 Prometheus 타깃이 up이다.
3. 엄격한 스모크가 통과한다. 자동 배포의 스모크는 기본 항목만 보므로 서버에서 한 번 직접 돌린다: `EXPECTED_ALERT_RULES=12 EXPECTED_PROFILE=prod ./ops/smoke.sh`. 설정 파일만 바뀐 배포도 그 서비스가 다시 만들어진다(위 "설정 파일만 바뀐 배포", #63). 이 스모크가 "알림 규칙이 N개다"로 실패하면 서버 저장소가 배포한 커밋인지(`sudo -H -u gyeongjung-deploy git -C /opt/gyeongjung rev-parse HEAD`) 먼저 본다.
4. `backup` 서비스가 첫 백업을 만들었고 `restore-drill.sh`로 복원이 통과한다. **첫 배포 직후의 백업은 worker가 DB 스키마를 만들기 전에 떠서 테이블이 없을 수 있다.** 2026-11-29 첫 배포에서는 483바이트짜리 빈 덤프가 만들어졌고 리허설이 "백업에 테이블이 없다"로 거부했다. 지금은 그런 백업을 건너뛰므로(위 "서버 밖 백업") 백업 파일이 아직 없으면 다음 정기 백업(6시간 안)이나 `docker compose -p gyeongjung exec -T backup /ops/backup/backup.sh`로 만든 뒤 리허설한다(새 환경은 이 백업을 만들기 전에 5분 뒤 "백업 지표가 없습니다" 알림이 울리는 것이 정상이다). 리허설의 일회용 MySQL은 메모리를 약 640MB 쓴다(`drill-mysql`의 한도가 모자라면 서버에서 뜨지 않는다).
5. `OFFSITE_URL`을 채우면 백업이 서버 밖에 복사되고, 버킷의 14일 삭제 규칙과 비공개 설정이 맞다.
6. **일부러 실패시켜 확인한다**: 스모크가 실패하면 이전 이미지로 롤백된다, 배포 직전 백업이 실패하면 배포가 시작되지 않는다.
7. 배포 전후로 같은 서버의 다른 서비스의 컨테이너 상태와 열린 포트가 그대로이고 접속이 정상이다(배포 전 기록과 비교). 우리 컨테이너가 그쪽 포트를 쓰지 않는다.
8. 배포를 여러 번 한 뒤에도 우리 이미지 수가 늘지 않고(직전 이미지만 유지) 다른 서비스의 이미지는 그대로다.
9. 배포 키로 허용된 두 명령 외에는 실제로 거부된다.
10. `timedatectl`이 `System clock synchronized: yes`이고 서버 `.env` 권한이 600이다.
11. 첫 배포 뒤 외부 업타임 핑을 등록해서 호스트가 내려간 것을 감지한다.

## 하지 않는 것
- 서버에서 이미지 빌드, 서버 재부팅, Docker 데몬 재시작, 서버 전체 정리 명령, 호스트 전체 하드닝(SSH 설정, 방화벽 변경). 같은 서버의 다른 서비스를 멈추거나 바꿀 수 있어서다.
- 배포 사용자에게 sudo나 셸 권한을 주는 것. 배포 승인 버튼(혼자 운영해서 머지가 곧 승인이다, #61).
- 로컬 `.env`나 비밀을 저장소와 이슈에 올리는 것.
