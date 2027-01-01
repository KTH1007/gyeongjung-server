# syntax=docker/dockerfile:1

FROM eclipse-temurin:25-jdk AS builder
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY build-logic build-logic
COPY config config
COPY app app
COPY shared shared
COPY station station
COPY schedule schedule
COPY collector collector
COPY passage passage
COPY status status
COPY ops ops
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon :app:bootJar \
    && java -Djarmode=tools -jar app/build/libs/app.jar extract --layers --destination /extracted

FROM eclipse-temurin:25-jre
# 베이스 이미지가 아직 담지 않은 보안 수정을 받는다. 이미지 취약점 스캔은 수정 버전이 있는 HIGH 이상이 있으면 실패하므로 베이스 이미지의
# 갱신이 늦으면 모든 빌드가 막힌다(2026-12-09 glibc CVE-2026-136270). 베이스 이미지가 따라잡으면 올릴 것이 없어 아무 일도 하지 않는다.
# pebble은 베이스 이미지에 들어 있지만 앱이 쓰지 않는 Go 실행 파일이라 apt로 고쳐지지 않아 지운다(#97).
RUN apt-get update \
    && apt-get upgrade -y --no-install-recommends \
    && rm -rf /var/lib/apt/lists/* \
    && rm -f /usr/bin/pebble
ENV TZ=UTC \
    LOGGING_FILE_NAME=/var/log/gyeongjung/gyeongjung.log
RUN groupadd --system --gid 10001 app \
    && useradd --system --uid 10001 --gid app --no-create-home app \
    && mkdir -p /var/log/gyeongjung \
    && chown app:app /var/log/gyeongjung
WORKDIR /app
# 바뀌는 빈도가 낮은 레이어를 위에 둬서 코드만 바뀌면 의존성 레이어가 캐시를 쓴다
COPY --from=builder /extracted/dependencies/ ./
COPY --from=builder /extracted/spring-boot-loader/ ./
COPY --from=builder /extracted/snapshot-dependencies/ ./
COPY --from=builder /extracted/application/ ./
# 같은 서버에서 우리 이미지만 골라 정리하는 기준이다 (ops/prune-images.sh)
LABEL project=gyeongjung
# ghcr는 이 라벨로 패키지를 이 저장소에 연결한다
LABEL org.opencontainers.image.source=https://github.com/KTH1007/gyeongjung-server
USER app
HEALTHCHECK --interval=30s --timeout=3s --start-period=60s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8081 && printf 'GET /actuator/health HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q '\"status\":\"UP\"' <&3"]
ENTRYPOINT ["java", "-jar", "app.jar"]
