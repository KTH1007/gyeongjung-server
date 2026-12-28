plugins {
    id("gyeongjung.java-conventions")
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":station"))
    implementation(project(":collector"))
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-web")
    implementation("org.slf4j:slf4j-api")
    // API 문서 설명용이다. 실행할 때는 없어도 되고, 문서를 만드는 springdoc은 app이 로컬에서만 쓴다.
    compileOnly(libs.swagger.annotations)
    testImplementation(testFixtures(project(":shared")))
}
