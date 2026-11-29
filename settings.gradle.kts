pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "megalith-micro"

include("micro-base-java")

for (library in listOf("common-arch-java", "common-contract-java", "common-native-hints-java", "cache-java")) {
    include(library)
    project(":$library").projectDir = file("libs/java/$library")
}
