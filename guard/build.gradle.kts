// The guard engine: pure Kotlin on the JVM. No Android plugin, no dependency beyond the Kotlin standard library
// (the test source set adds JUnit). The pattern pack is handed in as a string by the host.
// The Kotlin Gradle plugin is already on the build's classpath (the root build declares it for the app), and Gradle
// refuses a second request that names a version, so the plugin is applied by id alone.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin { jvmToolchain(21) }

// The command-line runner lives in its own source set so the engine's main source set stays free of file and
// process access. The bake-off runs the shipping engine through it (make guard-run).
val cli: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

val guardCliJar by tasks.registering(Jar::class) {
    archiveBaseName.set("guard-cli")
    dependsOn(tasks.named("cliClasses"), tasks.named("classes"))
    from(cli.output)
    from(sourceSets.main.get().output)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith(".jar") }.map { zipTree(it) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes["Main-Class"] = "ai.talkingrock.guard.cli.GuardCliKt" }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging { events("failed") }
}
