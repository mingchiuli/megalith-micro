import org.springframework.boot.gradle.tasks.bundling.BootJar
import org.springframework.boot.gradle.tasks.bundling.BootBuildImage
import io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension
import org.graalvm.buildtools.gradle.dsl.GraalVMExtension
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.plugins.ide.eclipse.model.AbstractClasspathEntry
import org.gradle.plugins.ide.eclipse.model.Classpath
import org.gradle.plugins.ide.eclipse.model.EclipseModel

plugins {
    // Only declare plugin versions, don't apply to root project
    id("io.spring.dependency-management") version "1.1.7" apply false
    id("org.springframework.boot") version "4.2.0" apply false
    id("org.graalvm.buildtools.native") version "1.1.20" apply false
    id("org.hibernate.orm") version "7.4.17.Final" apply false
}

subprojects {
    repositories { mavenCentral() }

    group = "wiki.chiu.megalith"

    // Set default version for all modules (cache-java sets its own release version)
    if (name != "cache-java") {
        version = "latest"
    }

    // Apply plugins to all subprojects
    plugins.apply("java")
    plugins.apply("io.spring.dependency-management")
    plugins.apply("org.springframework.boot")  // Apply to all modules for -parameters and AOT
    plugins.apply("eclipse")

    tasks.withType<Test> {
        useJUnitPlatform()
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
    }

    dependencies {
        add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
        if (name.startsWith("micro-")) {
            add("testImplementation", "com.tngtech.archunit:archunit-junit5")
            add("testImplementation", project(":common-arch-java"))
        }
    }

    // Configure jar tasks based on module type
    if (name.startsWith("micro-")) {
        plugins.apply("org.graalvm.buildtools.native")

        if (name == "micro-base-java") {
            plugins.apply("org.hibernate.orm")
            configure<org.hibernate.orm.tooling.gradle.HibernateOrmSpec> {
                enhancement {
                    classNames.set(listOf(
                        "wiki.chiu.micro.user.adapter.out.persistence.entity.MenuEntity",
                        "wiki.chiu.micro.user.adapter.out.persistence.entity.RoleEntity",
                        "wiki.chiu.micro.user.adapter.out.persistence.entity.RoleDataPermissionEntity"
                    ))
                }
            }
        }

        // Configure GraalVM Native Image compilation (仅用于本地测试)
        configure<GraalVMExtension> {
            binaries {
                named("main") {
                    imageName.set(project.name.removeSuffix("-java"))
                    // 本地测试专用的编译参数
                    val localHeapSize = project.findProperty("localNativeHeapSize") as String? ?: "256m"

                    buildArgs.addAll(
                        "-march=compatibility",
                        "-R:MaxHeapSize=$localHeapSize",
                        "-H:+SharedArenaSupport",
                    )

                    // 启用快速构建（测试环境）
                    quickBuild.set(true)
                    verbose.set(false)
                }
            }
        }


        // Configure bootBuildImage for all microservices
        tasks.named<BootBuildImage>("bootBuildImage") {
            builder.set("docker.io/paketobuildpacks/builder-noble-java-tiny:0.0.200")

            buildpacks = listOf(
                "docker.io/paketobuildpacks/oracle",
                "urn:cnb:builder:paketo-buildpacks/java-native-image",
                "docker.io/paketobuildpacks/health-checker"
            )

            // Default heap size, can be overridden in individual modules
            val heapSize = project.findProperty("nativeImageHeapSize") as String? ?: "128m"

            environment = mapOf(
                "BP_NATIVE_IMAGE_BUILD_ARGUMENTS" to """
                    -march=compatibility
                    --gc=G1
                    -R:MaxHeapSize=$heapSize
                    -O3
                    -J-XX:MaxRAMPercentage=90.0
                    -H:+MLCallCountProfileInference
                    -H:+SharedArenaSupport
                    -H:+TrackPrimitiveValues
                    -H:+UsePredicates
                """.trimIndent(),
                "BP_HEALTH_CHECKER_ENABLED" to "true"
            )

            docker {
                publish.set(true)
                publishRegistry {
                    imageName.set("docker.io/mingchiuli/megalith-${project.name.removeSuffix("-java")}:${version}")
                    url.set("https://docker.io")
                    username.set(System.getenv("DOCKER_USERNAME"))
                    password.set(System.getenv("DOCKER_PWD"))
                }
            }
        }
    } else {
        // Library modules: generate plain jar
        tasks.named<BootJar>("bootJar") {
            enabled = false
        }
    }

    configure<EclipseModel> {
        classpath {
            val javaSourceSets = project.extensions.getByType<SourceSetContainer>()
            sourceSets = javaSourceSets.matching { it.name != "aot" && it.name != "aotTest" }
            file {
                whenMerged(Action<Classpath> {
                    entries.removeAll { entry ->
                        entry is AbstractClasspathEntry &&
                                (entry.path.startsWith("build/generated/aot") ||
                                        entry.path.contains("/build/generated/aot"))
                    }
                })
            }
        }
    }

    configure<DependencyManagementExtension> {
        dependencies {
            // Coordinates the Spring Boot BOM does not manage: pinned once here so every
            // module can declare them without a version.
            dependency("com.tngtech.archunit:archunit:1.5.1")
            dependency("com.tngtech.archunit:archunit-junit5:1.5.1")
            dependency("org.redisson:redisson:4.8.0")
        }
    }

    configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_25
    }
}
