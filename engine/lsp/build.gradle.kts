plugins {
    id("assembly.java")
}

dependencies {
    implementation(project(":workspace"))
    implementation(project(":engine"))
    implementation(project(":canonical-json"))
    implementation(libs.slf4j.api)
}

val replayClasspath = rootProject.layout.projectDirectory.dir("build-logic/build/lsp-replay-classpath")
val replayFiles = files(replayClasspath, fileTree(replayClasspath) { include("*.jar") })
val prepareReplay = gradle.includedBuild("build-logic").task(":lspReplayClasspath")

dependencies {
    add("conformanceImplementation", replayFiles)
    add("conformanceImplementation", testFixtures(project(":engine")))
}

tasks.named("compileConformanceJava") {
    dependsOn(prepareReplay)
}

tasks.named<Test>("conformance") {
    dependsOn(":engine:memberPresentationConformance")
    dependsOn(prepareReplay, ":cli:jar", ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar", ":workspace:jar", ":engine:jar",
        ":canonical-json:jar", ":extension-api:jar", ":logging:jar", ":sync-protocol:jar", ":world:jar",
        ":cli:libraryJars")
    systemProperty("assembly.engineDir", rootProject.projectDir.absolutePath)
    inputs.files(replayFiles).withPropertyName("replayClasspath")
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
