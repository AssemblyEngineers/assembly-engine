package org.assemblyengine.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;

/// A throwaway repository laid out like the real one (`engine/` beside `contracts/`), whose build
/// applies the real convention plugins and gate checks, so a gate fixture runs through exactly the
/// configuration the engine uses.
public final class NestedBuild {
  private static final String ENGINE_DIR = System.getProperty("assembly.engineDir");
  private static final String GRADLE_HOME = System.getProperty("assembly.gradleUserHome");

  private final Path repository;
  private final Path engine;
  private final List<String> modules = new ArrayList<>();
  private final Map<String, String> environment = new LinkedHashMap<>();
  private boolean generateFixtures;

  /// A throwaway repository rooted at a directory, with no modules yet.
  public NestedBuild(Path repository) {
    this.repository = repository;
    this.engine = repository.resolve("engine");
  }

  /// The root of the throwaway repository.
  public Path repository() {
    return repository;
  }

  /// Builds the fixture view from this repository's recipes instead of using prepared fixture
  /// copies.
  public void generateFixtures() {
    generateFixtures = true;
  }

  /// Adds a module with a build script body and returns its directory.
  public Path module(String name, String buildScript) {
    modules.add(name);
    Path directory = engine.resolve(name);
    write(
        directory.resolve("build.gradle.kts"), "plugins { id(\"assembly.java\") }\n" + buildScript);
    return directory;
  }

  /// Sets an environment variable for the Gradle runs that follow.
  void environment(String name, String value) {
    environment.put(name, value);
  }

  /// Writes a file under the repository, creating directories.
  public void write(Path path, String content) {
    try {
      Files.createDirectories(path.getParent());
      Files.writeString(path, content, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Writes a file under the engine directory, creating directories.
  public void writeInEngine(String relative, String content) {
    write(engine.resolve(relative), content);
  }

  /// Writes settings and the root build, then runs Gradle expecting a failure.
  public BuildResult fails(String... arguments) {
    return runner(arguments).buildAndFail();
  }

  /// Writes settings and the root build, then runs Gradle expecting success.
  public BuildResult succeeds(String... arguments) {
    return runner(arguments).build();
  }

  private GradleRunner runner(String... arguments) {
    writeSettings();
    List<String> all = new ArrayList<>(List.of(arguments));
    all.add("--stacktrace");
    if (!generateFixtures) {
      all.add("-Passembly.fixtureRoot=" + engine.resolve("conformance/fixtures").toAbsolutePath());
    }
    // A case edits files between two builds on one daemon, and the file watcher can learn of an
    // edit after the next build has started, so under load that build would reuse the old state.
    all.add("--no-watch-fs");
    // The test task already compiles these plugins, so each fixture needs only their classpath.
    return GradleRunner.create()
        .withProjectDir(engine.toFile())
        .withPluginClasspath()
        .withTestKitDir(Path.of(GRADLE_HOME).toFile())
        .withArguments(all)
        .withEnvironment(environmentForRun())
        .forwardOutput();
  }

  // GradleRunner replaces the environment rather than extending it, and the daemon needs the
  // caller's. The variables a fixture sets are the only difference.
  private Map<String, String> environmentForRun() {
    var merged = new LinkedHashMap<>(System.getenv());
    merged.remove("ASSEMBLY_PR_LABELS");
    merged.putAll(environment);
    return merged;
  }

  private void writeSettings() {
    String include = String.join(", ", modules.stream().map(m -> "\"" + m + "\"").toList());
    // Relative fixture paths keep settings identical so Gradle can reuse its compiled script.
    write(
        engine.resolve("settings.gradle.kts"),
        """
        dependencyResolutionManagement {
          repositories {
            mavenCentral()
            maven { url = uri("../local-repo") }
          }
          versionCatalogs { create("libs") { from(files("%1$s/gradle/libs.versions.toml")) } }
        }
        includeBuild("%1$s/gate-checks")
        rootProject.name = "fixture"
        %2$s
        """
            .formatted(ENGINE_DIR, modules.isEmpty() ? "" : "include(" + include + ")"));
    write(engine.resolve("build.gradle.kts"), "plugins { id(\"assembly.repository\") }\n");
    write(
        engine.resolve("gradle.properties"),
        "org.gradle.jvmargs=-Xmx1g "
            + String.join(
                " ",
                List.of("api", "file", "parser", "tree", "util", "code", "comp", "main").stream()
                    .map(
                        m -> "--add-exports=jdk.compiler/com.sun.tools.javac." + m + "=ALL-UNNAMED")
                    .toList())
            + "\n");
  }

  /// Publishes an empty library to the fixture's local Maven repository.
  public void publishEmptyLibrary(String group, String artifact) {
    Path directory =
        repository
            .resolve("local-repo")
            .resolve(group.replace('.', '/'))
            .resolve(artifact)
            .resolve("1.0");
    write(
        directory.resolve(artifact + "-1.0.pom"),
        "<project><modelVersion>4.0.0</modelVersion><groupId>%s</groupId><artifactId>%s</artifactId><version>1.0</version></project>"
            .formatted(group, artifact));
  }
}
