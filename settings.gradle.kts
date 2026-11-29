pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "megalith-micro"

include(
        "micro-base-java",
        "api-base-java",
        "common-arch-java",
        "common-contract-java",
        "common-rpc-java",
        "common-web-java",
        "common-auth-web-java",
        "common-observability-java",
        "common-messaging-java",
        "common-native-hints-java",
        "common-scheduling-java",
        "common-outbox-java",
        "common-export-java",
        "cache-java"
)
