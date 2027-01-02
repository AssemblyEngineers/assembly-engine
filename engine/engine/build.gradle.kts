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

// The same release label used by the CLI follows the Engine into standalone clients.
val writeReceiptVersion = tasks.register("writeReceiptVersion") {
    val release = providers.gradleProperty("releaseVersion").get()
    val file = layout.buildDirectory.file("receipt-version/version.txt")
    inputs.property("release", release)
    outputs.file(file).withPropertyName("file")
    doLast { file.get().asFile.writeText(release + "\n") }
}

// The editor's guidance quotes the findings catalog, so the catalog itself ships as a resource
// beside the code that reads it rather than as a second copy in source.
tasks.named<ProcessResources>("processResources") {
    from(writeReceiptVersion) {
        into("org/assemblyengine/engine/receipt")
    }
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
    if (project.hasProperty("wholeOwnershipCost")) {
        maxHeapSize = "4g"
        systemProperty("wholeOwnershipCost", project.property("wholeOwnershipCost"))
    } else {
        filter.excludeTestsMatching("org.assemblyengine.engine.ownership.OwnedTrialTest")
    }
    inputs.file(layout.projectDirectory.file("src/conformance/resources/fixture-runs.txt"))
    // FindingPairsTest checks source-level constant pairs, including calls in the CLI.
    inputs.files(fileTree("src/main/java"), fileTree("../cli/src/main/java"))
        .withPropertyName("findingSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

val presentationReplay = sourceSets.named("conformance")
tasks.register<Test>("memberPresentationConformance") {
    description = "Runs the registration and lowering cases for member presentation."
    group = "verification"
    testClassesDirs = presentationReplay.get().output.classesDirs
    classpath = presentationReplay.get().runtimeClasspath
    filter.includeTestsMatching("org.assemblyengine.engine.*.MemberPresentation*ConformanceTest")
}
