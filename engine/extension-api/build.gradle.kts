import net.ltgt.gradle.errorprone.errorprone

plugins {
    id("assembly.java")
}

version = "0.5.23"
description = "Assembly Engine extension API for deterministic component lowering"
apply(from = rootProject.file("gradle/api-publication.gradle"))
// The runtime launcher uses fixed module names independent of publication versions.
tasks.jar { archiveVersion.set("") }

// The curved line tests walk lines that can be millions of cells long. A walk that does not end
// must fail its test, not hold the build. The slowest test takes under 5 seconds, so 60 seconds
// leaves a margin of more than 10 times, and a loop that ignores an interrupt is left on a thread
// of its own.
tasks.named<Test>("test") {
    systemProperty("junit.jupiter.execution.timeout.default", "60 s")
    systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "SEPARATE_THREAD")
}

// A test compares the bands a path lays with those the band fixtures' model works out from the
// contract alone. The model and the walked paths model it lays lines with use the JDK alone, so
// their sources are compiled into the tests as they are, rather than shared through a dependency.
val bandModel = layout.buildDirectory.dir("generated/sources/bandModel/java")
val copyBandModel =
    tasks.register<Sync>("copyBandModel") {
        from(rootProject.layout.projectDirectory.dir("build-logic/src/main/java")) {
            include("org/assemblyengine/build/fixtures/Bands.java")
            include("org/assemblyengine/build/fixtures/CurvedPaths.java")
        }
        into(bandModel)
    }
sourceSets.named("test") { java.srcDir(copyBandModel) }

// The model is held to the build logic's checks where it lives, not to this module's.
tasks.named<JavaCompile>("compileTestJava") {
    options.errorprone.excludedPaths.set(".*/generated/sources/bandModel/.*")
}

// The package of a path's lines is exported only to the engine, which depends on this API and
// cannot be on its compile module path. Keep that qualified boundary without javac's absent-target
// warning. Add the exception after the convention's -Xlint:all, for this module's main compile only.
afterEvaluate {
    tasks.named<JavaCompile>("compileJava") {
        options.compilerArgs.add("-Xlint:-module")
    }
}
