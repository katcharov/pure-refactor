plugins {
    // Provisions the JDK 21 toolchain the IntelliJ Platform Gradle Plugin requires to build against IC 2025.2 (build
    // 252) when no local JDK 21 is installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "intellij-refactor"
