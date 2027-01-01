plugins {
    id("gyeongjung.java-conventions")
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":ops"))
    implementation(project(":station"))
    implementation(project(":collector"))
    implementation(project(":schedule"))
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.slf4j:slf4j-api")
}
