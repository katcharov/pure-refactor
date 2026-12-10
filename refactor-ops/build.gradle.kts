plugins {
    java
    application
}

// The refactor-ops CLI (see README.md), built and run from within this directory with its own wrapper.

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

application {
    mainClass.set("com.mongodb.tools.refactorops.cli.RefactorOpsCli")
}

tasks.test {
    useJUnitPlatform()
    // Slow tests (a real IntelliJ daemon) are opt-in: -Drefactorops.runSlowIntegrationTests=true
    listOf("refactorops.runSlowIntegrationTests", "refactorops.intellij.cacheDirForTest").forEach { key ->
        System.getProperty(key)?.let { systemProperty(key, it) }
    }
}
