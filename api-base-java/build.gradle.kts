plugins {
    `java-library`
}

dependencies {
    api(project(":common-contract-java"))
    api("org.springframework:spring-context")
    api("org.springframework:spring-web")
}
