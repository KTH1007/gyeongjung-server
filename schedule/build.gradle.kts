plugins {
    id("gyeongjung.java-conventions")
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":ops"))
    implementation(project(":station"))
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework:spring-web")
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    testImplementation(testFixtures(project(":shared")))
    testImplementation(libs.wiremock.standalone)
}
