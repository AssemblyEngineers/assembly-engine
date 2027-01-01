import java.nio.charset.StandardCharsets
import java.nio.file.Files

plugins {
    `java-gradle-plugin`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    implementation(libs.spotless.plugin)
    implementation(libs.errorprone.plugin)
    implementation(libs.json.schema.validator)
    implementation(libs.ecj)

    testImplementation(gradleTestKit())
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

gradlePlugin {
    plugins {
        register("assemblyJava") {
            id = "assembly.java"
            implementationClass = "org.assemblyengine.build.AssemblyJavaPlugin"
        }
        register("assemblyRepository") {
            id = "assembly.repository"
            implementationClass = "org.assemblyengine.build.AssemblyRepositoryPlugin"
        }
    }
}

// The editor's compiler preferences, which the Eclipse compiler gate below and the gate tests read.
val editorPreferences = rootDir.resolve("../../.vscode/java.prefs")

// Observer controls execute the real child termination code without depending on another build's
// undeclared class directories. Only the pipe and process boundary and its JSON values are needed.
val observerRuntimeSources = tasks.register<Sync>("observerRuntimeSources") {
    from(fileTree("../serve/src/main/java") {
        include("**/Child.java", "**/Launcher.java", "**/Outbound.java", "**/Frames.java", "**/ControlTransfer.java")
    })
    from(fileTree("../canonical-json/src/main/java") { exclude("module-info.java") })
    // Isolate the selected sources so javac cannot discover neighboring module descriptors.
    into(layout.buildDirectory.dir("observer-runtime-sources"))
}

val compileObserverRuntime = tasks.register<JavaCompile>("compileObserverRuntime") {
    source(observerRuntimeSources)
    classpath = sourceSets.main.get().compileClasspath
    destinationDirectory = layout.buildDirectory.dir("observer-runtime")
    javaCompiler = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(25) }
    options.release = 25
}

// This build cannot depend on the root build that consumes its plugins.
val fixtureRepository = layout.projectDirectory.dir("../..")
val fixtureLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
val fixtureSources = files(
    fixtureRepository.dir("engine/conformance"),
    fixtureRepository.dir("engine/extension-api/src/main/java"),
    fixtureRepository.dir("engine/engine/src/test/component-sources"),
    fixtureRepository.dir("engine/engine/src/test/resources"),
)
val fixtureToolchain = fixtureLauncher.map { launcher ->
    val home = launcher.metadata.installationPath
    listOf(home.file("release"), home.file("lib/modules"), home.file("bin/java"), home.file("bin/javac"))
}
fun fixtureLinks(sources: FileCollection) = providers.provider {
    sources.files.flatMap { root ->
        if (!root.exists()) emptyList() else Files.walk(root.toPath()).use { paths ->
            paths.filter { Files.isSymbolicLink(it) }.map { path ->
                fixtureRepository.asFile.toPath().relativize(path).toString() + "=" + Files.readSymbolicLink(path)
            }.toList()
        }
    }.sorted()
}
val fixtureInventoryFiles = files(
    fixtureRepository.dir("engine/conformance"),
    fixtureRepository.dir("engine/engine/src/test/resources"),
    fixtureRepository.dir("engine/packs"),
    fixtureRepository.dir("engine/gradle/wrapper"),
)
val fixtureJarInventory = tasks.register<JavaExec>("fixtureJarInventory") {
    group = "verification"
    description = "Checks the independent inventory before fixture generation."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.assemblyengine.build.fixtures.FixtureJars"
    javaLauncher = fixtureLauncher
    args("--inventory", fixtureRepository.asFile.absolutePath)
    val stamp = layout.buildDirectory.file("gates/fixtureJarInventory.passed")
    inputs.files(fixtureInventoryFiles).withPropertyName("inventoryFiles").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("symbolicLinks", fixtureLinks(fixtureInventoryFiles))
    outputs.file(stamp).withPropertyName("passed")
    doFirst { Files.deleteIfExists(stamp.get().asFile.toPath()) }
    doLast {
        val path = stamp.get().asFile.toPath()
        Files.createDirectories(path.parent)
        Files.writeString(path, "passed\n", StandardCharsets.UTF_8)
    }
}
val fixtureJars = tasks.register<JavaExec>("fixtureJars") {
    group = "build"
    description = "Builds fixture inputs independently of the consuming root build."
    dependsOn(fixtureJarInventory)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.assemblyengine.build.fixtures.FixtureJars"
    javaLauncher = fixtureLauncher
    val output = layout.buildDirectory.dir("conformance-fixtures")
    val resources = layout.buildDirectory.dir("test-resources")
    val stamp = layout.buildDirectory.file("conformance-fixtures.passed")
    val work = layout.buildDirectory.dir("tmp/fixtureJars")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(fixtureRepository.asFile.absolutePath, output.get().asFile.absolutePath, work.get().asFile.absolutePath)
    })
    inputs.files(fixtureSources).withPropertyName("fixtureSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fixtureToolchain).withPropertyName("fixtureToolchain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("fixtureSymbolicLinks", fixtureLinks(fixtureSources))
    outputs.dir(output).withPropertyName("fixtureRoot")
    outputs.dir(resources).withPropertyName("testResources")
    outputs.file(stamp).withPropertyName("passed")
    localState.register(work)
    doFirst { Files.deleteIfExists(stamp.get().asFile.toPath()) }
}

// An explicit maintenance prerequisite compares generated bytes before source archive removal.
tasks.register<JavaExec>("fixtureJarsLegacyCompare") {
    group = "verification"
    description = "Compares source-built fixture archives against the existing source archives."
    dependsOn(tasks.classes)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "org.assemblyengine.build.fixtures.FixtureJars"
    javaLauncher = fixtureLauncher
    args(
        "--legacy-compare",
        fixtureRepository.asFile.absolutePath,
        fixtureRepository.dir("engine/build/legacy-conformance-fixtures").asFile.absolutePath,
        fixtureRepository.dir("engine/build/legacy-fixture-compiler").asFile.absolutePath,
    )
    inputs.files(fixtureSources).withPropertyName("fixtureSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fixtureToolchain).withPropertyName("fixtureToolchain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("fixtureSymbolicLinks", fixtureLinks(fixtureSources))
}
val suppliedFixtureRoot = providers.gradleProperty("assembly.fixtureRoot")
val fixtureRoot = if (suppliedFixtureRoot.isPresent) {
    layout.dir(suppliedFixtureRoot.map { file(it) })
} else {
    fixtureJars.map { layout.buildDirectory.dir("conformance-fixtures").get() }
}

tasks.test {
    useJUnitPlatform()
    // The gate tests run nested builds against the checked-in catalog and the gate-checks build.
    systemProperty("assembly.engineDir", rootDir.parentFile.absolutePath)
    if (!suppliedFixtureRoot.isPresent) {
        dependsOn(fixtureJars)
    }
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dassembly.fixtureRoot=${fixtureRoot.get().asFile.absolutePath}")
    })
    val fixtureBuilderClasspath = sourceSets.main.get().runtimeClasspath
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dassembly.fixtureBuilderClasspath=${fixtureBuilderClasspath.asPath}")
    })
    inputs.files(fixtureBuilderClasspath).withPropertyName("fixtureBuilderClasspath")
        .withNormalizer(ClasspathNormalizer::class)
    dependsOn(compileObserverRuntime)
    systemProperty("assembly.observerRuntimeClasspath",
        compileObserverRuntime.get().destinationDirectory.get().asFile.absolutePath)
    inputs.files(compileObserverRuntime).withPropertyName("observerRuntime")
        .withNormalizer(ClasspathNormalizer::class)
    // Nested daemons stay between cases and keep locks on the caches of their Gradle home. A machine
    // that runs other builds beside this one gives them a home of their own, so those don't wait.
    systemProperty("assembly.gradleUserHome",
        providers.environmentVariable("ASSEMBLY_NESTED_GRADLE_HOME")
            .orElse(gradle.gradleUserHomeDir.absolutePath).get())
    // A real build loads the plugin from this jar, whose resource directory is listed differently
    // from the class directory the tests run on, so one test reads the gates from the jar itself.
    dependsOn(tasks.jar)
    systemProperty("assembly.pluginJar", tasks.jar.get().archiveFile.get().asFile.absolutePath)
    // Nearly every case runs a nested Gradle build in a temporary repository of its own, and each
    // waits on that build with the machine's cores mostly free. Gradle divides test classes between forks.
    // Jupiter divides the cases instead. Limit concurrency because each case starts a nested build.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    systemProperty("junit.jupiter.execution.parallel.config.strategy", "fixed")
    systemProperty("junit.jupiter.execution.parallel.config.fixed.parallelism", "4")
    // Without a cap Jupiter adds a thread whenever a class waits on its cases, which started dozens
    // of nested daemons at once and timed out on Gradle's shared locks.
    systemProperty("junit.jupiter.execution.parallel.config.fixed.max-pool-size", "4")
    // The gate tests read the contracts, the language grammar among them, the shared fixtures, the
    // checked-in block packs and the editor's compiler preferences by path at run time, so an edit
    // to any of them must rerun the tests instead of leaving the task up to date or restored from
    // the cache. BuildLogicInputsTest fails when a declaration is removed.
    inputs.file(editorPreferences)
        .withPropertyName("editorPreferences")
        .withPathSensitivity(PathSensitivity.NONE)
    inputs.dir(rootDir.resolve("../../contracts"))
        .withPropertyName("contracts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(fixtureRoot)
        .withPropertyName("conformanceFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fixtureSources).withPropertyName("fixtureSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fixtureToolchain).withPropertyName("fixtureToolchain").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("fixtureSymbolicLinks", fixtureLinks(fixtureSources))
    inputs.dir(rootDir.resolve("../packs"))
        .withPropertyName("packs")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// This build defines the convention plugins, so it cannot apply them to itself. Its own sources
// run the same Eclipse compiler gate through the compiler's main class, with the stamp the
// plugins' gates write. Both source sets take their null annotations from the main classpath, as
// the plugins' gates do.
val eclipseGates = listOf("main", "test").map { sourceSetName ->
    val sourceSet = sourceSets.named(sourceSetName)
    tasks.register<JavaExec>(if (sourceSetName == "main") "ecjJava" else "ecjTestJava") {
        group = "verification"
        description = "Compiles the $sourceSetName sources with the Eclipse compiler under .vscode/java.prefs."
        val stamp = layout.buildDirectory.file("gates/$name.passed")
        val work = layout.buildDirectory.dir("tmp/$name")

        dependsOn(sourceSet.map { it.classesTaskName })
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass = "org.assemblyengine.build.EclipseDiagnostics"
        argumentProviders.add(CommandLineArgumentProvider {
            val compileClasspath = sourceSet.get().compileClasspath.files.joinToString(File.pathSeparator)
            val annotationClasspath = sourceSets.main.get().compileClasspath.files.joinToString(File.pathSeparator)
            // The order EclipseDiagnostics.main reads: stamp, preferences, work directory, release,
            // module path or not, the classpath that decides the null annotations, the classpath,
            // then the sources.
            listOf(
                stamp.get().asFile.absolutePath,
                editorPreferences.absolutePath,
                work.get().asFile.absolutePath,
                "25",
                "false",
                annotationClasspath,
                compileClasspath,
            ) + sourceSet.get().allJava.files.map { it.absolutePath }.sorted()
        })

        inputs.files(sourceSet.map { it.allJava })
            .withPropertyName("sources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.files(sourceSet.map { it.compileClasspath })
            .withPropertyName("compileClasspath")
            .withNormalizer(ClasspathNormalizer::class)
        inputs.files(sourceSets.main.map { it.compileClasspath })
            .withPropertyName("annotationClasspath")
            .withNormalizer(ClasspathNormalizer::class)
        inputs.file(editorPreferences).withPropertyName("preferences")
        outputs.file(stamp).withPropertyName("passed")
    }
}

tasks.check {
    dependsOn(eclipseGates)
}

// Expose the replay and its independent reference implementation to the module's conformance run.
tasks.register<Sync>("lspReplayClasspath") {
    dependsOn(tasks.testClasses)
    inputs.dir(fixtureRoot).withPropertyName("fixtureRoot").withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle's own jar brings a logger for SLF4J that prints to standard output. The conformance run
    // starts `ae` on this class path, where that logger would take the place of the log file's.
    from(sourceSets.test.get().runtimeClasspath) { exclude("gradle-api-*.jar") }
    into(layout.buildDirectory.dir("lsp-replay-classpath"))
}
