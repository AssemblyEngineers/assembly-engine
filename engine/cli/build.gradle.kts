plugins {
    id("assembly.java")
}

dependencies {
    implementation(project(":authoring"))
    implementation(project(":canonical-json"))
    implementation(project(":engine"))
    implementation(project(":lsp"))
    implementation(project(":serve"))
    implementation(libs.picocli)
    testImplementation(testFixtures(project(":serve")))
    add("conformanceImplementation", testFixtures(project(":engine")))
    add("conformanceImplementation", testFixtures(project(":authoring")))
    add("conformanceImplementation", testFixtures(project(":serve")))
}

// The distribution grants native access to org.assemblyengine.cli. Tests exercise the same
// descriptor-relative store operations from the classpath, where the module has no name.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    inputs.file(rootProject.file("../bin/ae-java"))
    dependsOn(tasks.jar, tasks.named("libraryJars"))
    dependsOn(
        ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar",
        ":workspace:jar", ":engine:jar", ":canonical-json:jar", ":extension-api:jar",
        ":sync-protocol:jar", ":world:jar"
    )
}

val replayClasspath = rootProject.layout.projectDirectory.dir("build-logic/build/lsp-replay-classpath")
val replayFiles = files(replayClasspath, fileTree(replayClasspath) { include("*.jar") })
val prepareReplay = gradle.includedBuild("build-logic").task(":lspReplayClasspath")
val cliTestClasses = layout.buildDirectory.dir("classes/java/test")

dependencies {
    add("conformanceImplementation", replayFiles)
    add("conformanceImplementation", files(cliTestClasses))
}

tasks.named("compileConformanceJava") {
    dependsOn(prepareReplay, tasks.testClasses)
}

tasks.named<Test>("conformance") {
    // Most of these tests start `ae` and wait for it, so several JVMs finish much sooner than one.
    // -PtestForks=1 runs them all in one.
    maxParallelForks = (findProperty("testForks") as String?)?.toInt() ?: 4
    dependsOn(prepareReplay, tasks.jar, tasks.named("libraryJars"), tasks.testClasses)
    dependsOn(
        ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar",
        ":workspace:jar", ":engine:jar", ":canonical-json:jar", ":extension-api:jar",
        ":sync-protocol:jar", ":world:jar"
    )
    systemProperty("assembly.engineDir", rootProject.projectDir.absolutePath)
    inputs.files(replayFiles).withPropertyName("replayClasspath")
    inputs.dir(cliTestClasses).withPropertyName("cliTestClasses")
    inputs.files(rootProject.file("../bin/ae"), rootProject.file("../bin/ae-java"))
    inputs.files(layout.projectDirectory.file("src/conformance/resources/solve-offer-fields.txt"),
        rootProject.file("../contracts/schemas/serve-job.schema.json"),
        rootProject.file("../contracts/schemas/serve-pending-solves.schema.json"),
        rootProject.file("../contracts/schemas/serve-jobs.schema.json"),
        rootProject.file("../contracts/schemas/serve-survey-params.schema.json"),
        rootProject.file("../contracts/schemas/solve-events.schema.json"))
        .withPropertyName("offerContracts")
}

// The finding catalog goes into the jar as the contract has it, in the package of the class that
// reads it, so `ae explain` answers from the catalog the tool was built with.
tasks.processResources {
    from(rootDir.resolve("../contracts/findings.json")) {
        into("org/assemblyengine/cli")
    }
}

// The jars of the libraries cli runs on, outside the Gradle cache, for a tool that starts `ae` in
// its own JVM from the built jars (engine/tools/TimeLoops.java). Not part of check.
tasks.register<Sync>("libraryJars") {
    from(
        configurations.runtimeClasspath.map { classpath ->
            classpath.incoming
                .artifactView { componentFilter { it is ModuleComponentIdentifier } }
                .files
        }
    )
    into(layout.buildDirectory.dir("library-jars"))
}

// The commands and their options as JSON, for documentation built outside this repository. Not
// part of check.
tasks.register<JavaExec>("commandReference") {
    group = "documentation"
    description = "Writes the commands of ae and their options to build/command-reference/commands.json."
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "org.assemblyengine.cli.CommandReference"
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
    val commands = layout.buildDirectory.file("command-reference/commands.json")
    outputs.file(commands).withPropertyName("commands")
    argumentProviders.add(CommandLineArgumentProvider { listOf(commands.get().asFile.absolutePath) })
}
