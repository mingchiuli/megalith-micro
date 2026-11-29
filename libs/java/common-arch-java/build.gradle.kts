dependencies {
    implementation("com.tngtech.archunit:archunit")
    testImplementation(project(":common-contract-java"))
    testImplementation("org.springframework:spring-tx")
    testImplementation("org.springframework.data:spring-data-jpa")
}
