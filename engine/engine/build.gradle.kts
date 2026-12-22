plugins {
    id("assembly.java")
    `java-test-fixtures`
}

dependencies {
    // The lowering a solver calls takes and returns the extension API's forms and parts.
    api(project(":extension-api"))
    implementation(project(":sync-protocol"))
    implementation(project(":canonical-json"))
    implementation(project(":world"))
    testFixturesCompileOnly(libs.jspecify)
    testFixturesImplementation(project(":extension-api"))
    testFixturesImplementation(project(":world"))
    testFixturesImplementation(project(":canonical-json"))
    testFixturesImplementation(project(":sync-protocol"))
    testImplementation(testFixtures(project(":sync-protocol")))
}

// The editor's guidance quotes the findings catalog, so the catalog itself ships as a resource
// beside the code that reads it rather than as a second copy in source.
tasks.named<ProcessResources>("processResources") {
    from(rootProject.layout.projectDirectory.file("../contracts/findings.json")) {
        into("org/assemblyengine/engine/core")
    }
}

// Resource consumers load the same source-built archives as the shared fixture view.
val fixtureJars = rootProject.tasks.named<org.assemblyengine.build.FixtureJarsGenerate>("fixtureJars")
sourceSets.test {
    resources.exclude("generations/barrier.jar", "positions/positions.jar")
}
tasks.processTestResources {
    from(fixtureJars.flatMap { it.testResources })
}

tasks.test {
    inputs.file(layout.projectDirectory.file("src/conformance/resources/fixture-runs.txt"))
}

val presentationReplay = sourceSets.named("conformance")
tasks.register<Test>("memberPresentationConformance") {
    description = "Runs the registration and lowering cases for member presentation."
    group = "verification"
    testClassesDirs = presentationReplay.get().output.classesDirs
    classpath = presentationReplay.get().runtimeClasspath
    filter.includeTestsMatching("org.assemblyengine.engine.*.MemberPresentation*ConformanceTest")
}
