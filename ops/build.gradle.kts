plugins {
    id("gyeongjung.java-conventions")
}

dependencies {
    implementation(project(":shared"))
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-web")
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    testImplementation(testFixtures(project(":shared")))
    testImplementation(libs.wiremock.standalone)
}
