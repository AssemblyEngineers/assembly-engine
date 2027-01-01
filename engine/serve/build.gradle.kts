plugins {
    id("assembly.java")
    `java-test-fixtures`
}

dependencies {
    implementation(project(":workspace"))
    implementation(project(":engine"))
    implementation(project(":canonical-json"))
    implementation(libs.slf4j.api)
    testFixturesImplementation(project(":canonical-json"))
}

// These tests wait on pipes and on threads of the front. A wait that is never released must fail
// its test, not hold the build, and a read blocked on a pipe ignores an interrupt, so each test
// runs on a thread of its own that the timeout can leave behind.
tasks.named<Test>("test") {
    systemProperty("junit.jupiter.execution.timeout.default", "60 s")
    systemProperty("junit.jupiter.execution.timeout.thread.mode.default", "SEPARATE_THREAD")
}

// The conformance run replays cases against the packaged `ae serve`, which starts its compile
// process and worker from the same jars, so it needs every jar of the command line built.
val replayClasspath = rootProject.layout.projectDirectory.dir("build-logic/build/lsp-replay-classpath")
val replayFiles = files(replayClasspath, fileTree(replayClasspath) { include("*.jar") })
val prepareReplay = gradle.includedBuild("build-logic").task(":lspReplayClasspath")
val cliTestClasses = rootProject.layout.projectDirectory.dir("cli/build/classes/java/test")

dependencies {
    add("conformanceImplementation", replayFiles)
    add("conformanceImplementation", files(cliTestClasses))
}

tasks.named("compileConformanceJava") {
    dependsOn(prepareReplay, ":cli:compileTestJava")
}

tasks.named<Test>("conformance") {
    dependsOn(prepareReplay, ":cli:jar", ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar", ":workspace:jar", ":engine:jar",
        ":canonical-json:jar", ":extension-api:jar", ":logging:jar", ":sync-protocol:jar", ":world:jar",
        ":cli:libraryJars")
    classpath += files(rootProject.file("lsp/build/libs/lsp.jar"))
    systemProperty("assembly.engineDir", rootProject.projectDir.absolutePath)
    providers.systemProperty("assembly.workerFixtureEvidence").orNull?.let {
        systemProperty("assembly.workerFixtureEvidence", it)
    }
    inputs.files(replayFiles).withPropertyName("replayClasspath")
    inputs.dir(cliTestClasses).withPropertyName("cliTestClasses")
    inputs.files(rootProject.files(
        rootProject.file("cli/build/libs/cli.jar"), rootProject.file("authoring/build/libs/authoring.jar"),
        rootProject.file("authoring-api/build/libs/authoring-api.jar"), rootProject.file("lsp/build/libs/lsp.jar"),
        rootProject.file("serve/build/libs/serve.jar"), rootProject.file("workspace/build/libs/workspace.jar"),
        rootProject.file("engine/build/libs/engine.jar"), rootProject.file("canonical-json/build/libs/canonical-json.jar"),
        rootProject.file("extension-api/build/libs/extension-api.jar"), rootProject.file("sync-protocol/build/libs/sync-protocol.jar"),
        rootProject.file("world/build/libs/world.jar"), rootProject.file("logging/build/libs/logging.jar"),
        rootProject.file("cli/build/library-jars")))
        .withPropertyName("packagedRuntime")
}
