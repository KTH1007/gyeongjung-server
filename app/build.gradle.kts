plugins {
    id("gyeongjung.java-conventions")
    alias(libs.plugins.spring.boot)
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":ops"))
    implementation(project(":station"))
    implementation(project(":schedule"))
    implementation(project(":collector"))
    implementation(project(":passage"))
    implementation(project(":status"))
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.modulith:spring-modulith-starter-jpa")
    implementation("io.micrometer:micrometer-registry-prometheus")
    // API 문서 화면은 로컬(bootRun)에서만 쓴다. 설정으로 끄면 화면 파일이 /webjars에 남아 열리므로 운영 jar에 넣지 않는다.
    // Jackson을 빼지 않으면 springdoc이 요구하는 버전이 운영 jar의 버전까지 올린다. 대신 Boot가 정한 버전을 쓴다.
    developmentOnly(libs.springdoc.webmvc.ui) {
        exclude(group = "tools.jackson.core")
        exclude(group = "tools.jackson.dataformat")
        exclude(group = "com.fasterxml.jackson.core")
    }
    developmentOnly(platform(libs.spring.boot.dependencies))
    developmentOnly("tools.jackson.dataformat:jackson-dataformat-yaml")
    runtimeOnly("org.flywaydb:flyway-mysql")
    runtimeOnly("com.mysql:mysql-connector-j")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation(libs.archunit.junit5)
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation(testFixtures(project(":shared")))
}

tasks.bootJar {
    archiveFileName = "app.jar"
}

tasks.test {
    // 폴링과 통과 기록이 저절로 돌면 컨텍스트를 재사용하는 다른 시험의 DB와 잠금에 끼어들어서 끈다. 켜야 하는 시험은 직접 켠다.
    systemProperty("collector.polling.enabled", "false")
    systemProperty("passage.recording.enabled", "false")
    // 개발자 셸에 DISCORD_WEBHOOK_URL이 있어도 시험이 실제 채널로 보내지 않게 비운다.
    systemProperty("ops.discord.webhook-url", "")
    // 시험이 저장소의 다른 파일을 직접 읽는다. 입력으로 선언하지 않으면 그 파일만 고친 뒤 test가 UP-TO-DATE로 건너뛴다.
    inputs
        .files(
            rootProject.file("docker-compose.yml"),
            rootProject.file("docker-compose.prod.yml"),
            rootProject.file(".env.example"),
            rootProject.file("ops/smoke.sh"),
            rootProject.file("ops/prune-images.sh"),
            rootProject.file("ops/grafana/alerting/rules.yml"),
            rootProject.file("config/checkstyle/import-control.xml"),
        )
        .withPropertyName("repositoryFilesReadByTests")
    // 아직 src가 없는 모듈이 있어서 폴더가 없어도 빈 목록으로 처리되는 fileTree를 쓴다.
    listOf("shared", "ops", "station", "schedule", "collector", "passage", "status", "app").forEach { inputs.files(rootProject.fileTree("$it/src")) }
    // 문서, 스크립트, Dockerfile을 훑는 시험이 있다. RepositoryFiles가 훑는 범위(루트 파일, docs, ops, .github)와 같게 선언한다.
    inputs.files(
        rootProject.fileTree(rootProject.projectDir) { include("*.md", "*.yml", "*.yaml", "Dockerfile") },
    )
    listOf("docs", "ops", ".github").forEach {
        inputs.files(rootProject.fileTree(it) { exclude("**/build/**") })
    }
}
