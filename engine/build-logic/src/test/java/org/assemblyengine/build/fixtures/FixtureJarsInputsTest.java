package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.tools.ToolProvider;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises real generation task inputs, consumer reruns, missing outputs and failed success
/// stamps.
class FixtureJarsInputsTest {
  @TempDir Path temp;

  @Test
  void resourceChangesRebuildConsumerBytesAndUnchangedRunsAreUpToDate() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    NestedBuild build = consumer(fixture);
    BuildResult initial = run("resource-control", () -> build.succeeds(":consumer:test"));
    assertEquals(TaskOutcome.SUCCESS, initial.task(":fixtureJars").getOutcome());
    String first = fingerprint(fixture);
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        run("resource-unchanged", () -> build.succeeds(":consumer:test"))
            .task(":fixtureJars")
            .getOutcome());

    fixture.write(FixtureJarTestRepository.RESOURCE, "changed\n");
    updateDigest(
        fixture,
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        FixtureJarTestRepository.expected("changed\n"));
    BuildResult changed = run("resource-changed", () -> build.succeeds(":consumer:test"));

    assertEquals(TaskOutcome.SUCCESS, changed.task(":fixtureJars").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, changed.task(":consumer:test").getOutcome());
    assertNotEquals(first, fingerprint(fixture));
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        run("resource-changed-unchanged", () -> build.succeeds(":consumer:test"))
            .task(":consumer:test")
            .getOutcome());

    fixture.write(FixtureJarTestRepository.RESOURCE, FixtureJarTestRepository.PAYLOAD);
    updateDigest(
        fixture,
        FixtureJarTestRepository.expected("changed\n"),
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD));
    run("resource-restored", () -> build.succeeds(":consumer:test"));
    assertEquals(first, fingerprint(fixture));
  }

  @Test
  void metadataChangesInvalidateMaterializationAndConsumerFingerprints() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    NestedBuild build = consumer(fixture);
    run("metadata-control", () -> build.succeeds(":consumer:test"));
    String first = fingerprint(fixture);
    String recipe = Files.readString(fixture.manifest(), StandardCharsets.UTF_8);
    fixture.write(
        "engine/conformance/jars.json", recipe.replace("\"flags\": 2048", "\"flags\": 0"));
    int noFlags = 0;
    byte[] changedArchive =
        FixtureJarTestRepository.expected(
            FixtureJarTestRepository.ENTRY,
            FixtureJarTestRepository.PAYLOAD.getBytes(StandardCharsets.UTF_8),
            noFlags);
    updateDigest(
        fixture,
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        changedArchive);

    BuildResult changed = run("metadata-changed", () -> build.succeeds(":consumer:test"));

    assertEquals(TaskOutcome.SUCCESS, changed.task(":fixtureJars").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, changed.task(":consumer:test").getOutcome());
    assertNotEquals(first, fingerprint(fixture));
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        run("metadata-unchanged", () -> build.succeeds(":consumer:test"))
            .task(":fixtureJars")
            .getOutcome());

    updateDigest(
        fixture,
        changedArchive,
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD));
    fixture.write("engine/conformance/jars.json", recipe);
    run("metadata-restored", () -> build.succeeds(":consumer:test"));
    assertEquals(first, fingerprint(fixture));
  }

  @Test
  void javaChangesRecompileWithoutReusingAnEarlierClassMap() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    String source =
        "package example; public final class Entry { public int value() { return 1; } }\n";
    fixture.write("engine/conformance/jar-inputs/java/example/Entry.java", source);
    String recipe =
        fixture
            .recipe()
            .replace(
                "\"units\": {}",
                """
                "units": {"entry":{"sources":["engine/conformance/jar-inputs/java"],"classpath":[],"compiler":"release25"}}
                """
                    .strip())
            .replace("\"name\": \"payload.txt\"", "\"name\": \"example/Entry.class\"")
            .replace(
                "{\"file\": \"engine/conformance/jar-inputs/value.txt\"}",
                "{\"class\":{\"unit\":\"entry\",\"path\":\"example/Entry.class\"}}");
    fixture.write("engine/conformance/jars.json", recipe);
    int utf8 = 2048;
    byte[] firstClass =
        independentClass(
            fixture.repository().resolve("engine/conformance/jar-inputs/java/example/Entry.java"),
            temp.resolve("control-first"));
    byte[] firstArchive =
        FixtureJarTestRepository.expected("example/Entry.class", firstClass, utf8);
    updateDigest(
        fixture, FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD), firstArchive);
    NestedBuild build = consumer(fixture);
    run("java-control", () -> build.succeeds(":consumer:test"));
    String first = fingerprint(fixture);

    fixture.write(
        "engine/conformance/jar-inputs/java/example/Entry.java",
        source.replace("return 1", "return 2"));
    byte[] changedClass =
        independentClass(
            fixture.repository().resolve("engine/conformance/jar-inputs/java/example/Entry.java"),
            temp.resolve("control-second"));
    byte[] changedArchive =
        FixtureJarTestRepository.expected("example/Entry.class", changedClass, utf8);
    updateDigest(fixture, firstArchive, changedArchive);
    BuildResult changed = run("java-changed", () -> build.succeeds(":consumer:test"));

    assertNotEquals(
        FixtureJarTestRepository.digest(firstClass), FixtureJarTestRepository.digest(changedClass));
    assertEquals(TaskOutcome.SUCCESS, changed.task(":fixtureJars").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, changed.task(":consumer:test").getOutcome());
    assertNotEquals(first, fingerprint(fixture));
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        run("java-unchanged", () -> build.succeeds(":consumer:test"))
            .task(":fixtureJars")
            .getOutcome());

    fixture.write("engine/conformance/jar-inputs/java/example/Entry.java", source);
    updateDigest(fixture, changedArchive, firstArchive);
    run("java-restored", () -> build.succeeds(":consumer:test"));
    assertEquals(first, fingerprint(fixture));
  }

  @Test
  void missingOutputsRebuildAndFailedGenerationNeverKeepsItsSuccessStamp() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    NestedBuild build = consumer(fixture);
    run("missing-control", () -> build.succeeds(":consumer:test"));
    Path stamp = fixture.repository().resolve("engine/build/conformance-fixtures.passed");
    assertTrue(Files.exists(stamp));
    Path output =
        fixture.repository().resolve("engine/build/conformance-fixtures").resolve(fixture.jar());
    Files.delete(output);
    retain("missing-output");

    BuildResult restored = run("missing-regenerated", () -> build.succeeds(":consumer:test"));
    assertEquals(TaskOutcome.SUCCESS, restored.task(":fixtureJars").getOutcome());
    assertArrayEquals(
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        Files.readAllBytes(output));
    Files.delete(fixture.repository().resolve(FixtureJarTestRepository.RESOURCE));
    BuildResult failure = run("missing-resource-refused", () -> build.fails(":consumer:test"));

    assertEquals(TaskOutcome.FAILED, failure.task(":fixtureJars").getOutcome());
    assertFalse(Files.exists(stamp));
    assertFalse(Files.exists(output));
    assertEquals(
        TaskOutcome.FAILED,
        run("missing-resource-refused-again", () -> build.fails(":consumer:test"))
            .task(":fixtureJars")
            .getOutcome());
    assertFalse(Files.exists(stamp));

    fixture.write(FixtureJarTestRepository.RESOURCE, FixtureJarTestRepository.PAYLOAD);
    run("missing-resource-restored", () -> build.succeeds(":consumer:test"));
    assertArrayEquals(
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        Files.readAllBytes(output));
  }

  @Test
  void equalByteSymlinkInputsCannotReuseSuccessfulGeneration() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    NestedBuild build = consumer(fixture);
    run("symlink-control", () -> build.succeeds(":consumer:test"));
    Path stamp = fixture.repository().resolve("engine/build/conformance-fixtures.passed");
    assertTrue(Files.exists(stamp));
    Path resource = fixture.repository().resolve(FixtureJarTestRepository.RESOURCE);
    Path target = temp.resolve("equal-value.txt");
    Files.writeString(target, FixtureJarTestRepository.PAYLOAD, StandardCharsets.UTF_8);
    Files.delete(resource);
    Files.createSymbolicLink(resource, target);

    BuildResult failure = run("symlink-refused", () -> build.fails(":consumer:test"));

    assertEquals(TaskOutcome.FAILED, failure.task(":fixtureJars").getOutcome());
    assertFalse(Files.exists(stamp));

    Files.delete(resource);
    fixture.write(FixtureJarTestRepository.RESOURCE, FixtureJarTestRepository.PAYLOAD);
    run("symlink-restored", () -> build.succeeds(":consumer:test"));
    assertEquals(
        FixtureJarTestRepository.digest(
            FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD)),
        fingerprint(fixture));
  }

  @Test
  void inventoryFailureDoesNotReuseAPreviousSuccessStamp() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    NestedBuild build = consumer(fixture);
    run("inventory-control", () -> build.succeeds(":consumer:test"));
    fixture.write("engine/conformance/fixtures/new-unclassified.jar", "not an archive");

    BuildResult failure = run("inventory-refused", () -> build.fails(":consumer:test"));

    assertEquals(TaskOutcome.FAILED, failure.task(":fixtureJarInventory").getOutcome());
    assertFalse(
        Files.exists(
            fixture.repository().resolve("engine/build/gates/fixtureJarInventory.passed")));
    assertEquals(
        TaskOutcome.FAILED,
        run("inventory-refused-again", () -> build.fails(":consumer:test"))
            .task(":fixtureJarInventory")
            .getOutcome());

    Files.delete(fixture.repository().resolve("engine/conformance/fixtures/new-unclassified.jar"));
    run("inventory-restored", () -> build.succeeds(":consumer:test"));
    assertEquals(
        FixtureJarTestRepository.digest(
            FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD)),
        fingerprint(fixture));
  }

  @Test
  void coldFixtureGenerationBuildsContentAddressedArchives() throws IOException {
    Path checkout = Path.of(System.getProperty("assembly.engineDir")).getParent();
    Path repository = temp.resolve("repository");
    var files = new FixtureFiles(checkout, repository);
    for (String relative :
        List.of(
            "engine/conformance",
            "engine/extension-api/src/main/java",
            "engine/authoring-api/src/main/java/module-info.java",
            "engine/engine/src/test/component-sources",
            "engine/engine/src/test/resources",
            "engine/packs",
            "engine/gradle/wrapper",
            "contracts")) {
      files.copy(relative, relative);
    }
    var build = new NestedBuild(repository);
    build.generateFixtures();
    Path generated = repository.resolve("engine/build/conformance-fixtures");
    String archive = "components/registered/.ae/components";
    assertFalse(Files.exists(generated));
    try (var source =
        Files.walk(repository.resolve("engine/conformance/fixtures/components/registered"))) {
      assertEquals(0, source.filter(path -> path.toString().endsWith(".jar")).count());
    }

    BuildResult result = run("cold-fixtures", () -> build.succeeds("fixtureJars"));

    assertEquals(TaskOutcome.SUCCESS, result.task(":fixtureJars").getOutcome());
    try (var archives = Files.list(generated.resolve(archive))) {
      var jars = archives.filter(path -> path.toString().endsWith(".jar")).toList();
      assertEquals(2, jars.size());
      for (Path jar : jars) {
        assertEquals(
            jar.getFileName().toString().replace(".jar", ""),
            FixtureJarTestRepository.digest(Files.readAllBytes(jar)));
      }
    }
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        run("unchanged-fixtures", () -> build.succeeds("fixtureJars"))
            .task(":fixtureJars")
            .getOutcome());
  }

  /// Retains every actual build state before an assertion or temporary-directory cleanup can lose
  /// it.
  private BuildResult run(String step, Supplier<BuildResult> action) throws IOException {
    Path evidence = evidence(step);
    Files.createDirectories(evidence);
    try {
      BuildResult result = action.get();
      Files.writeString(
          evidence.resolve("console.txt"), result.getOutput(), StandardCharsets.UTF_8);
      return result;
    } finally {
      retain(step);
    }
  }

  private Path evidence(String step) {
    return Path.of("build/reports/fixture-inputs")
        .toAbsolutePath()
        .resolve(temp.getFileName())
        .resolve(step);
  }

  /// Keeps source inputs, independent controls, compiler logs, classes, output jars and consumer
  /// bytes.
  private void retain(String step) throws IOException {
    Path destination = evidence(step);
    Files.createDirectories(destination);
    copyEvidence(temp, destination.resolve("state"));
    Path implementation = destination.getParent().resolve("implementation");
    String classpath = System.getProperty("assembly.fixtureBuilderClasspath");
    if (!Files.exists(implementation)) {
      Files.createDirectories(implementation);
      int index = 0;
      for (String entry : classpath.split(File.pathSeparator)) {
        copyEvidence(Path.of(entry), implementation.resolve(Integer.toString(index++)));
      }
      Files.writeString(implementation.resolve("classpath.txt"), classpath, StandardCharsets.UTF_8);
    }
    var hashes = new ArrayList<String>();
    for (Path tree : List.of(destination.resolve("state"), implementation)) {
      try (var paths = Files.walk(tree)) {
        for (Path path : paths.sorted().toList()) {
          if (Files.isSymbolicLink(path)) {
            hashes.add(
                destination.getParent().relativize(path) + " link " + Files.readSymbolicLink(path));
          } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            hashes.add(
                destination.getParent().relativize(path)
                    + " "
                    + FixtureJarTestRepository.digest(Files.readAllBytes(path)));
          }
        }
      }
    }
    Files.write(destination.resolve("sha256.txt"), hashes, StandardCharsets.UTF_8);
  }

  /// Copies evidence without following fixture links or retaining Gradle's mutable caches.
  private static void copyEvidence(Path source, Path destination) throws IOException {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path relative = source.relativize(path);
        if (relative.startsWith("repository/engine/.gradle")
            || relative.startsWith("repository/local-repo")) {
          continue;
        }
        Path target = destination.resolve(relative.toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
          Files.createDirectories(target);
        } else {
          Files.createDirectories(target.getParent());
          Files.copy(path, target, LinkOption.NOFOLLOW_LINKS);
        }
      }
    }
  }

  /// Makes the real test convention consume the generated jar and publish its observed byte digest.
  private static NestedBuild consumer(FixtureJarTestRepository fixture) {
    var build = new NestedBuild(fixture.repository());
    build.generateFixtures();
    Path module =
        build.module(
            "consumer",
            """
            dependencies {
              testImplementation(platform(libs.junit.bom))
              testImplementation(libs.junit.jupiter)
              testRuntimeOnly(libs.junit.launcher)
            }
            """);
    build.write(
        module.resolve("src/test/java/example/GeneratedInputTest.java"),
        """
        package example;
        import static org.junit.jupiter.api.Assertions.assertEquals;
        import java.nio.file.Files;
        import java.nio.file.Path;
        import java.security.MessageDigest;
        import java.util.HexFormat;
        import org.junit.jupiter.api.Test;
        /// Reads the real generated input rather than a source archive.
        class GeneratedInputTest {
          @Test void readsPreparedArchive() throws Exception {
            Path root = Path.of(System.getProperty("assembly.fixtureRoot"));
            try (var paths = Files.walk(root)) {
              var archives = paths.filter(p -> p.toString().endsWith(".jar")).toList();
              assertEquals(1, archives.size());
              byte[] bytes = Files.readAllBytes(archives.getFirst());
              String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
              Files.writeString(Path.of("build/consumer-input.sha256"), hash);
            }
          }
        }
        """);
    return build;
  }

  private static String fingerprint(FixtureJarTestRepository fixture) throws IOException {
    return Files.readString(
        fixture.repository().resolve("engine/consumer/build/consumer-input.sha256"));
  }

  /// Updates only the throwaway recipe and independent catalog to the independently calculated
  /// bytes.
  private static void updateDigest(FixtureJarTestRepository fixture, byte[] before, byte[] after)
      throws IOException {
    String previous = FixtureJarTestRepository.digest(before);
    String changed = FixtureJarTestRepository.digest(after);
    for (String relative :
        new String[] {
          "engine/conformance/jars.json", "engine/conformance/jar-inputs/inventory.json"
        }) {
      String text = Files.readString(fixture.repository().resolve(relative));
      assertTrue(text.contains(previous), relative);
      fixture.write(relative, text.replace(previous, changed));
    }
  }

  /// Compiles expected class bytes in a separate compiler tree, never reading the materializer's
  /// work.
  private static byte[] independentClass(Path source, Path output) throws IOException {
    Files.createDirectories(output);
    var arguments =
        List.of(
            "--release",
            "25",
            "-g:none",
            "-implicit:none",
            "-proc:none",
            "-encoding",
            "UTF-8",
            "-d",
            output.toString(),
            source.toString());
    Files.write(output.resolve("compiler-inputs.txt"), arguments, StandardCharsets.UTF_8);
    Files.copy(source, output.resolve("Entry.java"));
    var console = new ByteArrayOutputStream();
    int status =
        ToolProvider.getSystemJavaCompiler()
            .run(null, console, console, arguments.toArray(String[]::new));
    Files.write(output.resolve("compiler.log"), console.toByteArray());
    assertEquals(0, status, "independent expected-class compilation failed");
    return Files.readAllBytes(output.resolve("example/Entry.class"));
  }
}
