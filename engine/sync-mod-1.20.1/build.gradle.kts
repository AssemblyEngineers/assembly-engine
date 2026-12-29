plugins {
    id("assembly.java")
    id("fabric-loom") version "1.19.1"
}

assembly {
    javaLevel = 17
    versionModule = true
}

version = providers.gradleProperty("releaseVersion").get()

// The name a server owner sees in the mods folder.
base { archivesName = "assembly-sync-mc1.20.1" }

// The oldest loader a server can run the mod on. The mod compiles against it because the loader
// brings Mixin, whose annotations change shape between versions: an older loader cannot read what
// was compiled against a newer one, while a newer loader reads both.
val oldestLoader = "0.16.10"

tasks.processResources {
    val release = mapOf("version" to project.version.toString(), "loader" to oldestLoader)
    inputs.properties(release)
    filesMatching("fabric.mod.json") { expand(release) }
}

loom {
    mixin {
        useLegacyMixinAp.set(true)
        defaultRefmapName.set("assembly-sync.refmap.json")
    }
}

dependencies {
    minecraft("com.mojang:minecraft:1.20.1")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:$oldestLoader")
    implementation(project(":sync-core"))
    implementation(project(":canonical-json"))

    // The mod jar carries the core and what it runs on, because Fabric loads a mod from one jar.
    include(project(":sync-core"))
    include(project(":sync-protocol"))
    include(project(":canonical-json"))
}

// Loom puts the game on the main and test class paths only, and a conformance test of this module
// runs against the game's own registry, so the conformance class paths take the main ones.
configurations.named("conformanceCompileClasspath") {
    extendsFrom(configurations.getByName("compileClasspath"))
}
configurations.named("conformanceRuntimeClasspath") {
    extendsFrom(configurations.getByName("runtimeClasspath"))
}

// Two javac lints this module cannot satisfy under the convention's -Xlint:all -Werror, and both
// come from code it does not own. Guava, which the game ships, is annotated with Error Prone
// annotations that the game does not ship, so javac reports a [classfile] warning for each the
// moment code touches a block state. The Mixin annotation processor that Loom adds runs on every
// compile task and reports a [processing] warning on any one with no mixin annotation, such as the
// tests and the conformance tests; main has mixins, so it needs no exception and its processor
// errors still fail the build. The options must come after the convention's -Xlint:all.
afterEvaluate {
    tasks.withType<JavaCompile>().configureEach {
        options.compilerArgs.add("-Xlint:-classfile")
    }
    listOf("compileTestJava", "compileConformanceJava").forEach {
        tasks.named<JavaCompile>(it) {
            options.compilerArgs.add("-Xlint:-processing")
        }
    }
}
