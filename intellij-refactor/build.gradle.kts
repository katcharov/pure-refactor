plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.19.0"
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// The headless IntelliJ daemon behind refactor-ops' IntellijEngine (see README.md), built and run from within this
// directory with its own wrapper.
val SUPPRESSED_PLUGIN_IDS = listOf(
    "com.intellij.gradle",
    "org.jetbrains.plugins.gradle",
    "org.jetbrains.idea.gradle.dsl",
    "com.android.tools.gradle.dcl"
)

// The IntelliJ IDEA Community 2025.2 install the daemon runs on: -PideaHome=<path> (or ideaHome in a gradle.properties),
// else $IDEA_HOME, else the one standard install location that holds REQUIRED_IDE_BUILD (read from its product-
// info.json; none or several stop the build, naming what was found). refactor-ops applies the same rule (IdeaInstall)
// and passes -PideaHome when IDEA_HOME is unset.
val REQUIRED_IDE_BUILD = "IC-252.26830.84"
val userHome: String = System.getProperty("user.home")
fun installBuild(install: File): String? {
    val info = listOf(File(install, "Contents/Resources/product-info.json"), File(install, "product-info.json"))
        .firstOrNull { it.isFile } ?: return null
    val json = info.readText()
    val code = Regex("\"productCode\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: return null
    val build = Regex("\"buildNumber\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: return null
    return "$code-$build"
}
fun children(dir: File): List<File> = (dir.listFiles() ?: arrayOf()).filter { it.isDirectory }.sortedBy { it.name }
fun ideaHomeCandidates(): List<File> {
    val candidates = mutableListOf<File>()
    for (dir in listOf("/Applications", "$userHome/Applications")) {
        candidates += File(dir, "IntelliJ IDEA Community Edition.app")
        candidates += File(dir, "IntelliJ IDEA CE.app")
    }
    for (apps in listOf("$userHome/Library/Application Support/JetBrains/Toolbox/apps", "$userHome/.local/share/JetBrains/Toolbox/apps")) {
        candidates += File(apps, "intellij-idea-community-edition")
        for (channel in children(File(apps, "IDEA-C"))) {
            for (version in children(channel)) {
                candidates += version
                candidates += children(version)
            }
        }
    }
    candidates += children(File("/opt")).filter { it.name.startsWith("idea-IC") || it.name.startsWith("idea-community") }
    candidates += File("/snap/intellij-idea-community/current")
    return candidates
}
fun discoverIdeaHome(): String {
    val found = linkedMapOf<String, String>()
    for (candidate in ideaHomeCandidates()) {
        val build = installBuild(candidate) ?: continue
        found.putIfAbsent(candidate.canonicalPath, build)
    }
    val matching = found.filterValues { it == REQUIRED_IDE_BUILD }.keys
    if (matching.size == 1) {
        return matching.first()
    }
    throw GradleException(
        (if (matching.isEmpty()) "No IntelliJ IDEA install of build $REQUIRED_IDE_BUILD in the standard locations"
        else "${matching.size} IntelliJ IDEA installs of build $REQUIRED_IDE_BUILD in the standard locations") +
            (if (found.isEmpty()) " (none found at all)" else "; found: " + found.entries.joinToString { "${it.key} (${it.value})" }) +
            ": set IDEA_HOME or -PideaHome=<path>"
    )
}
val ideaCommunityHome: String = providers.gradleProperty("ideaHome")
    .orElse(providers.environmentVariable("IDEA_HOME"))
    .orElse(providers.provider { discoverIdeaHome() })
    .get()
if (!file(ideaCommunityHome).isDirectory) {
    throw GradleException("No IntelliJ IDEA Community 2025.2 install at '$ideaCommunityHome': set IDEA_HOME or -PideaHome=<path>")
}

dependencies {
    intellijPlatform {
        local(ideaCommunityHome)
        bundledPlugin("com.intellij.java")
        // NB: no Gradle plugin, on purpose.
        bundledPlugin("org.editorconfig.editorconfigjetbrains")
        // Groovy PSI for groovy-layout (GroovyLayout); the plugin is bundled and loaded anyway (Groovy usages are
        // rewritten).
        bundledPlugin("org.intellij.groovy")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

intellijPlatform {
    pluginConfiguration {
        id = "com.mongodb.tools.intellijrefactor"
        name = "IntelliJ Refactor Daemon"
        version = "0.6.1"
        ideaVersion {
            sinceBuild = "252"
            untilBuild = "252.*"
        }
    }
    buildSearchableOptions = false
}

tasks {
    // `runIde` uses the IntelliJ Platform Gradle Plugin's own sandbox (isolated config/system/plugins/ log dirs under
    // .intellijPlatform/sandbox) - never the user's real IDE configuration.
    runIde {
        jvmArgs(
            "-Djava.awt.headless=true",
            "-Dsplash=false",
            // The strongest guarantee this tool has that its project model is static: with the Gradle plugins
            // suppressed, no importer, no external-system project tracker and no unlinked-project auto-link exists in
            // the process at all, so none of them can rewrite the model after it has been checked.
            "-Didea.suppressed.plugins.id=" + SUPPRESSED_PLUGIN_IDS.joinToString(","),
            // TrustedProjects already auto-trusts in a headless environment; explicit anyway.
            "-Didea.trust.all.projects=true"
        )
        // Forwarded (opt-in, unset by default) so the daemon's cache directory and timeouts can be configured from the
        // command line without editing this file.
        listOf(
            "daemon.cacheDir",
            "daemon.requestTimeoutMs",
            "daemon.idleTimeoutMs",
            "daemon.flushTimeoutMs"
        ).forEach { key ->
            System.getProperty(key)?.let { systemProperty(key, it) }
        }
        // The appStarter command registered in META-INF/plugin.xml.
        args = listOf("refactorDaemon")
    }
}
