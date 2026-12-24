// Override default heap size for this service (needs more memory)
ext.set("nativeImageHeapSize", "256m")

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-rabbitmq")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("org.springframework.boot:spring-boot-http-client")
    implementation("io.opentelemetry.instrumentation:opentelemetry-logback-appender-1.0:2.34.0-alpha")
    implementation("org.redisson:redisson")
    implementation("tools.jackson.core:jackson-databind")
    implementation("io.micrometer:micrometer-core")
    runtimeOnly("com.fasterxml.jackson.core:jackson-databind")

    implementation("org.springframework.security:spring-security-crypto")
    implementation(project(":common-contract-java"))
    runtimeOnly(project(":common-native-hints-java"))
    runtimeOnly("org.mariadb.jdbc:mariadb-java-client")
}

val integrationTest = sourceSets.create("integrationTest")

// Repository annotation tests cannot see JdbcClient text blocks or migration scripts.
val checkNoSqlJoins by tasks.registering {
    group = "verification"
    val sources = files(
        fileTree("src/main/java") { include("**/adapter/out/persistence/**/*.java") },
        fileTree("src/main/resources") { include("**/*.sql") },
        rootProject.fileTree("docs/sql") { include("**/*.sql") }
    )
    inputs.files(sources)
    doLast {
        val keyword = Regex("""(?i)(?<!\.)\b(?:straight_)?join\b""")
        sources.forEach { file ->
            file.readLines().forEachIndexed { index, line ->
                val code = line.substringBefore("//").substringBefore("--")
                check(!keyword.containsMatchIn(code)) {
                    "$file:${index + 1}: use a scalar subquery or UNION ALL projection, not a SQL join"
                }
            }
        }
    }
}
tasks.named("check") { dependsOn(checkNoSqlJoins) }

integrationTest.resources.srcDir(rootProject.file("docs/sql"))
integrationTest.compileClasspath += sourceSets.main.get().output
integrationTest.runtimeClasspath += sourceSets.main.get().output
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    add(integrationTest.implementationConfigurationName, "org.testcontainers:testcontainers-junit-jupiter")
}

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Verifies blog startup, collaboration clients, and persistence against isolated middleware."
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    shouldRunAfter(tasks.test)
    useJUnitPlatform()
    val contractProbe = providers.environmentVariable("MICRO_BASE_CONTRACT_PROBE")
    inputs.property("contractProbeEnabled", contractProbe.isPresent)
    contractProbe.orNull?.let { inputs.file(it).withPropertyName("contractProbe") }
    val nativeExecutable = providers.environmentVariable("MICRO_BASE_NATIVE_EXECUTABLE")
    inputs.property("nativeSmokeEnabled", nativeExecutable.isPresent)
    nativeExecutable.orNull?.let { inputs.file(it).withPropertyName("nativeSmokeExecutable") }
}
