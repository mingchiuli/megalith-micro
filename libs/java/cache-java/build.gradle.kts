import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.tasks.javadoc.Javadoc
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.tasks.Jar
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    `java-library`
    `maven-publish`
    signing
}

val cacheVersion = providers.gradleProperty("cacheVersion")
version = cacheVersion.getOrElse("0.0.0-SNAPSHOT")

val stableVersionPattern = Regex("""(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)""")
val validateCacheReleaseVersion = tasks.register("validateCacheReleaseVersion") {
    group = "publishing"
    description = "Validates the stable SemVer supplied for a Maven Central release."

    doLast {
        check(cacheVersion.isPresent) {
            "A Maven Central release requires -PcacheVersion=<major>.<minor>.<patch>."
        }
        check(stableVersionPattern.matches(cacheVersion.get())) {
            "cacheVersion must be a stable SemVer in <major>.<minor>.<patch> format."
        }
    }
}

tasks.matching {
    it.name.endsWith("ToCentralStagingRepository")
}.configureEach {
    dependsOn(validateCacheReleaseVersion)
}

java {
    withJavadocJar()
    withSourcesJar()
}

val integrationTest = sourceSets.create("integrationTest")
integrationTest.compileClasspath += sourceSets.main.get().output
integrationTest.runtimeClasspath += sourceSets.main.get().output

configurations[integrationTest.implementationConfigurationName].extendsFrom(
    configurations.testImplementation.get()
)
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(
    configurations.testRuntimeOnly.get()
)

tasks.named<Jar>("jar") {
    archiveClassifier.set("")
}

tasks.named<Javadoc>("javadoc") {
    include(
        "wiki/chiu/micro/cache/annotation/**",
        "wiki/chiu/micro/cache/handler/**",
        "wiki/chiu/micro/cache/key/**",
    )
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            groupId = project.group.toString()
            artifactId = "megalith-cache-spring-boot-starter"
            version = project.version.toString()
            versionMapping {
                allVariants { fromResolutionResult() }
            }

            pom {
                name.set("Megalith Cache Spring Boot Starter")
                description.set("Two-level cache and distributed eviction support for Megalith")
                inceptionYear.set("2025")
                url.set("https://github.com/mingchiuli/megalith-micro/")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }

                developers {
                    developer {
                        id.set("chiu")
                        name.set("mingchiuli")
                        url.set("https://github.com/mingchiuli/")
                    }
                }
                scm {
                    url.set("https://github.com/mingchiuli/megalith-micro/")
                    connection.set("scm:git:https://github.com/mingchiuli/megalith-micro.git")
                    developerConnection.set("scm:git:ssh://git@github.com/mingchiuli/megalith-micro.git")
                }
            }
        }
    }

    repositories {
        maven {
            name = "centralStaging"
            url = uri(
                "https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/"
            )
            credentials {
                username = providers.gradleProperty("mavenCentralUsername").orNull
                password = providers.gradleProperty("mavenCentralPassword").orNull
            }
        }
    }
}

signing {
    val signingKey = providers.gradleProperty("signingInMemoryKey").orNull
    val signingPassword = providers.gradleProperty("signingInMemoryKeyPassword").orNull
    if (signingKey != null) {
        useInMemoryPgpKeys(signingKey, signingPassword)
    }
    sign(publishing.publications["mavenJava"])
}

val generatedPom = layout.buildDirectory.file("publications/mavenJava/pom-default.xml")
val validateCachePublication = tasks.register("validateCachePublication") {
    group = "verification"
    description = "Checks that the published starter POM exposes all required runtime APIs."
    dependsOn(tasks.named("generatePomFileForMavenJavaPublication"))
    inputs.file(generatedPom)

    doLast {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(generatedPom.get().asFile)
        val dependencies = document.getElementsByTagName("dependency")
        val scopes = buildMap {
            for (index in 0 until dependencies.length) {
                val dependency = dependencies.item(index)
                val children = dependency.childNodes
                var artifactId: String? = null
                var scope = "compile"
                for (childIndex in 0 until children.length) {
                    val child = children.item(childIndex)
                    when (child.nodeName) {
                        "artifactId" -> artifactId = child.textContent
                        "scope" -> scope = child.textContent
                    }
                }
                artifactId?.let { put(it, scope) }
            }
        }
        val requiredCompileDependencies = setOf(
            "megalith-native-hints",
            "spring-boot-starter",
            "spring-boot-starter-jackson",
            "redisson",
            "caffeine",
            "aspectjweaver",
            "micrometer-core",
        )
        requiredCompileDependencies.forEach { artifactId ->
            check(scopes[artifactId] == "compile") {
                "Published dependency $artifactId must have compile scope, but was ${scopes[artifactId] ?: "missing"}."
            }
        }
        val hintsDependency = (0 until dependencies.length).map { dependencies.item(it) }
            .first { it.textContent.contains("megalith-native-hints") }
        val version = hintsDependency.childNodes.let { children ->
            (0 until children.length).map { children.item(it) }
                .first { it.nodeName == "version" }.textContent
        }
        check(version == project.version.toString()) {
            "Native hints must be published with the cache starter version."
        }
    }
}

tasks.named("check") {
    dependsOn(validateCachePublication)
}

tasks.register<Test>("integrationTest") {
    group = "verification"
    description = "Runs cache integration tests against Redis and RabbitMQ containers."
    val rustInterop = providers.environmentVariable("CACHE_RUST_INTEROP").orElse("0")
    inputs.property("rustInterop", rustInterop)
    if (rustInterop.get() == "1") {
        inputs.files(rootProject.file("Cargo.toml"), rootProject.file("Cargo.lock"))
        inputs.files(rootProject.fileTree("libs/rust/cache-rs") {
            include("Cargo.toml", "src/**", "script/**", "tests/**", "macros-rs/Cargo.toml", "macros-rs/src/**")
        })
    }
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    shouldRunAfter(tasks.test)
    useJUnitPlatform { excludeTags("benchmark") }
}

tasks.register<Test>("benchmark") {
    group = "verification"
    description = "Measures cache performance against dedicated local Redis and RabbitMQ instances."
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform { includeTags("benchmark") }
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
    doFirst {
        check(System.getenv("CACHE_LOCAL_MIDDLEWARE") == "true") {
            "Set CACHE_LOCAL_MIDDLEWARE=true with dedicated benchmark middleware; see BENCHMARK.md."
        }
    }
}

dependencies {
    api(project(":common-native-hints-java"))
    api("org.springframework.boot:spring-boot-starter")
    api("org.springframework.boot:spring-boot-starter-jackson")
    api("org.redisson:redisson:4.8.0")
    api("com.github.ben-manes.caffeine:caffeine")
    api("org.aspectj:aspectjweaver")
    api("io.micrometer:micrometer-core")
    compileOnly("org.springframework.boot:spring-boot-rabbitmq")
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    testImplementation("org.springframework.boot:spring-boot-rabbitmq")
    testImplementation("com.tngtech.archunit:archunit-junit5")
    testImplementation(project(":common-arch-java"))
    add(
        integrationTest.implementationConfigurationName,
        "org.testcontainers:testcontainers-junit-jupiter",
    )
    add(
        integrationTest.implementationConfigurationName,
        "org.testcontainers:testcontainers-rabbitmq",
    )
}
