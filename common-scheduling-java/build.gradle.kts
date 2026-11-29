plugins {
    `java-library`
}

dependencies {
    runtimeOnly(project(":common-native-hints-java"))
    api("org.redisson:redisson")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework:spring-context")
}
