# 경중또늦네

경의중앙선 열차가 늦으면 웹 푸시로 알려주는 PWA입니다. 지금 얼마나 늦는지뿐 아니라, 이 시간대에 평소 얼마나 늦는지도 보여줍니다.

## 기능

- 경의중앙선 전 구간(문산~지평, 지선 포함)의 열차 위치를 수집하고 이력을 저장합니다.
- 역, 방향, 행선지별로 시간표 대비 지연을 판정합니다.
- 요일과 시간대별 지연 확률, 역 사이 구간 지체 시간을 계산합니다.
- 역, 방향, 행선지를 구독하면 지연될 때 웹 푸시를 보냅니다. 회원가입은 없습니다.

## 기술 스택

Java 25, Spring Boot 4.2, Gradle(Kotlin DSL), MySQL 8.4, Flyway, Spring Modulith, Micrometer, Prometheus, Grafana, Docker Compose, GitHub Actions

## API 문서

로컬에서 api를 띄우고 `http://localhost:8080/swagger-ui.html`을 엽니다. 운영에는 문서 화면이 없습니다.

처음이라면 `.env.example`을 `.env`로 복사하고 `DB_PASSWORD`와 `GRAFANA_ADMIN_PASSWORD`를 채웁니다.

```bash
docker compose up -d mysql
APP_ROLE=api SERVER_PORT=8080 SPRING_PROFILES_ACTIVE=local DB_PASSWORD='<.env의 값>' ./gradlew :app:bootRun
```

인텔리제이로 실행할 때는 `GyeongjungApplication` 실행 설정에 같은 환경 변수를 넣습니다.

로컬에는 최근 열차 위치가 없어서 열차 목록은 비어 있습니다.

## 데이터 출처

- 서울 열린데이터광장: 실시간 열차 위치정보
- 국가철도공단: 열차별 운행시각표
- 한국천문연구원: 특일 정보

자세한 출처 표시는 [NOTICE](NOTICE)를 참고하세요.

## 라이선스

[MIT](LICENSE)
