plugins {
    id("assembly.java")
}

version = providers.gradleProperty("releaseVersion").get()
// The launchers name the jars of the modules, so no jar has a version in its name.
tasks.jar { archiveVersion.set("") }

dependencies {
    implementation(project(":authoring"))
    implementation(project(":canonical-json"))
    implementation(project(":engine"))
    implementation(project(":logging"))
    implementation(project(":lsp"))
    implementation(project(":serve"))
    implementation(libs.picocli)
    testImplementation(testFixtures(project(":engine")))
    testImplementation(testFixtures(project(":serve")))
    add("conformanceImplementation", testFixtures(project(":engine")))
    add("conformanceImplementation", testFixtures(project(":authoring")))
    add("conformanceImplementation", testFixtures(project(":serve")))
}

// The program that serves many `ae serve` sessions from one JVM, for the tests of a tool that starts
// `ae` often. It is no part of the ae that is packaged. It uses what the cli package keeps to itself,
// so whoever runs it patches its jar into the cli module.
val host = sourceSets.create("host") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations {
    named("hostImplementation") { extendsFrom(implementation.get()) }
    named("hostCompileOnly") { extendsFrom(compileOnly.get()) }
    named("hostAnnotationProcessor") { extendsFrom(named("errorprone").get()) }
}

val hostJar = tasks.register<Jar>("hostJar") {
    archiveFileName = "host.jar"
    destinationDirectory = layout.buildDirectory.dir("host-jar")
    from(host.output)
}

val hostClient = tasks.register<Exec>("hostClient") {
    val source = file("src/host/c/ae-host-client.c")
    val program = layout.buildDirectory.file("host-client/ae-host-client").get().asFile
    inputs.file(source).withPropertyName("source")
    outputs.file(program).withPropertyName("program")
    // The client is written for Unix sockets and threads, and the other tests run without it.
    val windows = System.getProperty("os.name").startsWith("Windows")
    onlyIf { !windows }
    commandLine("cc", "-std=c11", "-pthread", "-D_DEFAULT_SOURCE", "-D_DARWIN_C_SOURCE", "-O2", "-Wall",
        "-Wextra", "-Werror", "-o", program, source)
}

val testHost = tasks.register<Sync>("testHost") {
    group = "build"
    description = "Builds the shared test host and its client, in build/test-host."
    from(hostJar, hostClient)
    into(layout.buildDirectory.dir("test-host"))
}

dependencies {
    testImplementation(host.output)
}

// The replays in the build logic and the tests here tell the children of `ae` apart in the same way.
// The build logic cannot depend on this build and the class uses the JDK alone, so its source is
// compiled into the tests as it is.
val copyProcessCommandLine =
    tasks.register<Sync>("copyProcessCommandLine") {
        from(rootProject.layout.projectDirectory.dir("build-logic/src/test/java")) {
            include("org/assemblyengine/build/fixtures/ProcessCommandLine.java")
        }
        into(layout.buildDirectory.dir("generated/sources/processCommandLine/java"))
    }
sourceSets.named("test") { java.srcDir(copyProcessCommandLine) }

// The distribution grants native access to org.assemblyengine.cli. Tests exercise the same
// descriptor-relative store operations from the classpath, where the module has no name.
tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    inputs.file(rootProject.file("../bin/ae-java"))
    inputs.files(hostClient).withPropertyName("hostClient")
    systemProperty("assembly.hostClient", hostClient.get().outputs.files.singleFile.absolutePath)
    dependsOn(tasks.jar, tasks.named("libraryJars"))
    dependsOn(
        ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar",
        ":workspace:jar", ":engine:jar", ":canonical-json:jar", ":extension-api:jar",
        ":logging:jar", ":sync-protocol:jar", ":world:jar"
    )
}

val replayClasspath = rootProject.layout.projectDirectory.dir("build-logic/build/lsp-replay-classpath")
val replayFiles = files(replayClasspath, fileTree(replayClasspath) { include("*.jar") })
val prepareReplay = gradle.includedBuild("build-logic").task(":lspReplayClasspath")
val cliTestClasses = layout.buildDirectory.dir("classes/java/test")

// Exercise the same source-file tool an extension author runs against a saved site.
sourceSets.named("conformance") {
    java.srcDir(rootProject.file("tools/fresh"))
}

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
    // GitHub runs the two halves on machines of their own, with -PconformancePart=1/2 and 2/2. The
    // classes named Solve... take a little under half of the time. Every other class, so also a new
    // one, is in the second half.
    val part = findProperty("conformancePart") as String?
    require(part == null || part == "1/2" || part == "2/2") {
        "conformancePart is 1/2 or 2/2, not $part"
    }
    if (part != null) {
        val solves = part == "1/2"
        exclude { !it.isDirectory && it.name.startsWith("Solve") != solves }
        if (!solves) {
            // The hosted checks retain the log, not the test report directory.
            val coverage = layout.buildDirectory.file("reports/shared-world-coverage.tsv")
            doLast {
                val report = coverage.get().asFile
                if (report.isFile) logger.lifecycle(report.readText())
            }
        }
    }
    // The scaling tests at target size take long and are timed, so they run alone and only when
    // asked for with -PscalingTarget. -PscalingRuns sets how often each size is timed.
    if (project.hasProperty("scalingTarget")) {
        filter.includeTestsMatching("org.assemblyengine.cli.ScalingTargetTest")
        maxParallelForks = 1
        maxHeapSize = "8g"
        testLogging.showStandardStreams = true
        systemProperty("assembly.scalingRuns", findProperty("scalingRuns") ?: "3")
        outputs.upToDateWhen { false }
    } else {
        filter.excludeTestsMatching("org.assemblyengine.cli.ScalingTargetTest")
    }
    dependsOn(prepareReplay, tasks.jar, tasks.named("libraryJars"), tasks.testClasses)
    dependsOn(
        ":authoring:jar", ":authoring-api:jar", ":lsp:jar", ":serve:jar",
        ":workspace:jar", ":engine:jar", ":canonical-json:jar", ":extension-api:jar",
        ":logging:jar", ":sync-protocol:jar", ":world:jar"
    )
    systemProperty("assembly.engineDir", rootProject.projectDir.absolutePath)
    inputs.files(replayFiles).withPropertyName("replayClasspath")
    inputs.dir(cliTestClasses).withPropertyName("cliTestClasses")
    inputs.files(rootProject.file("../bin/ae"), rootProject.file("../bin/ae-java"))
    inputs.files(
        rootProject.file("../contracts/schemas/world-assembly-change.schema.json"),
        rootProject.file("../contracts/schemas/protections.schema.json")
    ).withPropertyName("assemblyChangeContracts")
    inputs.files(
        rootProject.file("../contracts/schemas/index-manifest.schema.json"),
        rootProject.file("../contracts/schemas/index-acceptance.schema.json"),
        rootProject.file("../contracts/schemas/plan-manifest.schema.json"),
        rootProject.file("../contracts/schemas/plan-cells.schema.json"),
        rootProject.file("../contracts/schemas/plan-downgrades.schema.json"),
        rootProject.file("../contracts/schemas/world-format.schema.json")
    ).withPropertyName("planContracts")
    inputs.files(layout.projectDirectory.file("src/conformance/resources/solve-offer-fields.txt"),
        rootProject.file("../contracts/schemas/check-solve.schema.json"),
        rootProject.file("../contracts/schemas/solution-bindings.schema.json"),
        rootProject.file("../contracts/schemas/serve-job.schema.json"),
        rootProject.file("../contracts/schemas/serve-pending-solves.schema.json"),
        rootProject.file("../contracts/schemas/serve-jobs.schema.json"),
        rootProject.file("../contracts/schemas/serve-survey-params.schema.json"),
        rootProject.file("../contracts/schemas/serve-tool-session.schema.json"),
        rootProject.file("../contracts/schemas/solve-events.schema.json"))
        .withPropertyName("offerContracts")
}

val writeVersion = tasks.register("writeVersion") {
    val release = version.toString()
    val file = layout.buildDirectory.file("version/version.txt")
    inputs.property("release", release)
    outputs.file(file).withPropertyName("file")
    doLast { file.get().asFile.writeText(release + "\n") }
}

// The finding catalog goes into the jar as the contract has it, in the package of the class that
// reads it, so `ae explain` answers from the catalog the tool was built with. So does the version
// `ae --version` prints.
tasks.processResources {
    from(listOf(rootDir.resolve("../contracts/findings.json"), writeVersion)) {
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

// The package of ae a person downloads: one folder with the launcher, the jars, the vanilla block
// pack and a Java runtime, so it runs where no Java is installed. A runtime holds the native code
// of one system, and jlink here makes it from the JDK of this build, so each build packages the
// system it runs on.
val packagedSystem = listOf(
    when (val name = System.getProperty("os.name")) {
        "Mac OS X" -> "macos"
        else -> name.lowercase()
    },
    when (val name = System.getProperty("os.arch")) {
        "aarch64" -> "arm64"
        "amd64", "x86_64" -> "x64"
        else -> name
    }
).joinToString("-")
val packageName = "ae-$version-$packagedSystem"

// The engine needs few modules, but a component's tools and solvers may use the whole platform, so
// the runtime has the standard library and the modules a program finds missing only as it runs:
// character sets, locale data, elliptic curve keys, host names and zip file systems. It leaves out
// the compiler and the other development tools.
val runtimeModules = listOf(
    "java.se", "jdk.accessibility", "jdk.charsets", "jdk.crypto.cryptoki", "jdk.crypto.ec",
    "jdk.httpserver", "jdk.localedata", "jdk.management", "jdk.naming.dns", "jdk.net",
    "jdk.security.auth", "jdk.unsupported", "jdk.xml.dom", "jdk.zipfs"
)

val runtimeImage = tasks.register<Exec>("runtimeImage") {
    val jdk = javaToolchains.launcherFor(java.toolchain).get().metadata
    val image = layout.buildDirectory.dir("runtime-image").get().asFile
    inputs.property("jdk", "${jdk.vendor} ${jdk.jvmVersion}")
    outputs.dir(image).withPropertyName("image")
    commandLine(
        jdk.installationPath.file("bin/jlink"), "--add-modules", runtimeModules.joinToString(","),
        "--strip-java-debug-attributes", "--no-header-files", "--no-man-pages",
        "--compress", "zip-6", "--output", image
    )
    // jlink refuses a folder that exists, and Gradle makes the folder of an output.
    doFirst { image.deleteRecursively() }
}

val release = version.toString()
val installScript = copySpec {
    from("src/package/install.sh")
    filter { line -> line.replace("@version@", release) }
}

val packageFolder = tasks.register<Sync>("packageFolder") {
    inputs.property("release", release)
    from("src/package/ae", rootProject.file("../LICENSE"))
    // ae update runs the script of the copy it updates.
    into("libexec") {
        from(rootProject.file("../bin/ae-java"))
        with(installScript)
    }
    into("lib") { from(tasks.jar, configurations.runtimeClasspath) }
    into("jdk") { from(runtimeImage) }
    into("packs/vanilla-1.20.1") {
        from(rootProject.file("packs/vanilla-1.20.1/vanilla-1.20.1.jar"))
    }
    // jlink makes some files read-only, which the next run of this task could not replace.
    eachFile {
        val writable = permissions.toUnixNumeric() or "200".toInt(radix = 8)
        permissions { unix(writable) }
    }
    into(layout.buildDirectory.dir("package"))
}

val packageAe = tasks.register<Tar>("packageAe") {
    group = "distribution"
    description = "Packages ae with its Java runtime for this system, in build/release."
    from(packageFolder) { into(packageName) }
    archiveFileName = "$packageName.tar.gz"
    destinationDirectory = layout.buildDirectory.dir("release")
    compression = Compression.GZIP
    // The launchers and the runtime's own programs are executable.
    useFileSystemPermissions()
}

val installer = tasks.register<Copy>("installer") {
    group = "distribution"
    description = "Writes the script that installs this version of ae, in build/release."
    inputs.property("release", release)
    with(installScript)
    into(layout.buildDirectory.dir("release"))
}

// Installs the package with the script a person runs and works on a site with it.
val packageCheck = tasks.register<Exec>("packageCheck") {
    val site = file("$rootDir/conformance/fixtures/plan-directory/one-box")
    val report = layout.buildDirectory.file("package-check/output.txt").get().asFile
    inputs.files(packageAe, installer, "src/package/check.sh").withPropertyName("package")
    inputs.dir(site).withPropertyName("site")
    outputs.file(report).withPropertyName("report")
    commandLine(
        "sh", file("src/package/check.sh"), packageAe.get().archiveFile.get().asFile,
        installer.get().destinationDir.resolve("install.sh"), site, version, report
    )
}
tasks.check { dependsOn(packageCheck) }
