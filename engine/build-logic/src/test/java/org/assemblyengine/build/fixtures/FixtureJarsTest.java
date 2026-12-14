package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.build.fixtures.FixtureJarArchive.Payload;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Descriptor;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Kind;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Metadata;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Node;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Transform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Pins source recipes, complete generated views, strict failures and independent JVM builds.
class FixtureJarsTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();
  private static final String RESOURCE_PREFIX = "engine/engine/src/test/resources/";

  @TempDir Path temp;

  @Test
  void storedArchiveMatchesAnIndependentByteSpecification() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);

    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());

    assertArrayEquals(
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        Files.readAllBytes(fixture.archive()));
    assertEquals(
        "A source-built archive.\n",
        Files.readString(fixture.output().resolve("example/site/case.txt")));
    assertFalse(
        Files.exists(
            fixture.repository().resolve("engine/conformance/fixtures").resolve(fixture.jar())));
  }

  @Test
  void duplicateOperationsPreservePayloadCrcOrderingAndRecalculateZipOffsets() throws IOException {
    var metadata = new Metadata(20, 10, 0, 0, 0, 33, "", "", "", 0, 0, Descriptor.NONE);
    byte[] source =
        FixtureJarArchive.write(
            List.of(new Payload("a.class", new byte[] {1, 2, 3}, metadata)), "");
    // Each stored payload has CRC 0x55bc801d. The second local header starts at byte 40.
    Map<String, String> specimens =
        Map.of(
            "a.class",
                "504b03040a0000000000000021001d80bc55030000000300000007000000612e636c617373010203504b03040a0000000000000021001d80bc55030000000300000007000000612e636c617373010203504b010214000a0000000000000021001d80bc550300000003000000070000000000000000000000000000000000612e636c617373504b010214000a0000000000000021001d80bc550300000003000000070000000000000000000000000028000000612e636c617373504b050600000000020002006a000000500000000000",
            "b.class",
                "504b03040a0000000000000021001d80bc55030000000300000007000000612e636c617373010203504b03040a0000000000000021001d80bc55030000000300000007000000622e636c617373010203504b010214000a0000000000000021001d80bc550300000003000000070000000000000000000000000000000000612e636c617373504b010214000a0000000000000021001d80bc550300000003000000070000000000000000000000000028000000622e636c617373504b050600000000020002006a000000500000000000",
            "META-INF/versions/25/a.class",
                "504b03040a0000000000000021001d80bc55030000000300000007000000612e636c617373010203504b03040a0000000000000021001d80bc5503000000030000001c0000004d4554412d494e462f76657273696f6e732f32352f612e636c617373010203504b010214000a0000000000000021001d80bc550300000003000000070000000000000000000000000000000000612e636c617373504b010214000a0000000000000021001d80bc5503000000030000001c00000000000000000000000000280000004d4554412d494e462f76657273696f6e732f32352f612e636c617373504b050600000000020002007f000000650000000000");

    for (var specimen : specimens.entrySet()) {
      Kind kind = specimen.getKey().equals("a.class") ? Kind.DUPLICATE_ENTRY : Kind.DUPLICATE_CLASS;
      var operands =
          new Node(
              JSON.readTree("{\"entry\":\"a.class\",\"name\":\"" + specimen.getKey() + "\"}"),
              "duplicate specimen");
      byte[] actual = FixtureJarArchive.transform(source, new Transform(kind, operands));
      assertArrayEquals(HexFormat.of().parseHex(specimen.getValue()), actual, specimen.getKey());
    }
  }

  @Test
  void duplicateOperationsRejectMissingAndAmbiguousSourceEntries() throws IOException {
    var metadata = new Metadata(20, 10, 0, 0, 0, 33, "", "", "", 0, 0, Descriptor.NONE);
    var payload = new Payload("a.class", new byte[] {1, 2, 3}, metadata);
    byte[] source = FixtureJarArchive.write(List.of(payload), "");
    var missing =
        new Transform(
            Kind.DUPLICATE_ENTRY,
            new Node(JSON.readTree("{\"entry\":\"missing.class\"}"), "missing specimen"));
    var repeated =
        new Transform(
            Kind.DUPLICATE_ENTRY,
            new Node(JSON.readTree("{\"entry\":\"a.class\"}"), "repeated specimen"));

    assertThrows(IOException.class, () -> FixtureJarArchive.transform(source, missing));
    byte[] ambiguous = FixtureJarArchive.transform(source, repeated);
    assertThrows(IOException.class, () -> FixtureJarArchive.transform(ambiguous, repeated));
  }

  @Test
  void missingGeneratedOutputIsNotSilentlySkipped() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());
    Files.delete(fixture.archive());

    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());

    assertArrayEquals(
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        Files.readAllBytes(fixture.archive()));
  }

  @Test
  void failedInputCannotReuseAnEarlierSuccessfulOutput() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());
    Files.delete(fixture.repository().resolve(FixtureJarTestRepository.RESOURCE));

    Exception failure =
        assertThrows(
            Exception.class,
            () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));

    assertTrue(messages(failure).contains("value.txt"), messages(failure));
    assertFalse(
        Files.exists(fixture.archive()),
        "failed generation retained its previous successful archive");
    assertThrows(
        Exception.class,
        () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
  }

  @Test
  void missingDeclaredSourceOrStubCannotReuseCompiledSuccess() throws IOException {
    for (String removed : List.of("entry/Entry.java", "stub/Stub.java")) {
      var fixture =
          new FixtureJarTestRepository(
              temp.resolve(removed.startsWith("entry") ? "source" : "stub"));
      fixture.write("entry/Entry.java", "public final class Entry extends Stub {}\n");
      fixture.write("stub/Stub.java", "public class Stub {}\n");
      String recipe =
          fixture
              .recipe()
              .replace(
                  "\"units\": {}",
                  """
                  "units": {
                    "entry": {"sources":["entry"],"classpath":["stub"],"compiler":"release25"},
                    "stub": {"sources":["stub"],"classpath":[],"compiler":"release25"}
                  }
                  """
                      .strip());
      fixture.write("engine/conformance/jars.json", recipe);
      FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());
      Files.delete(fixture.repository().resolve(removed));

      assertThrows(
          IOException.class,
          () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()),
          removed);
      assertFalse(Files.exists(fixture.archive()), removed);
      assertFalse(Files.exists(fixture.output().resolveSibling("output.passed")), removed);
    }
  }

  @Test
  void missingRecipeAndEmptyOutputInventoryAreRefused() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    fixture.write(
        "engine/conformance/jars.json",
        """
        {"format":1,"units":{},"archives":{},"outputs":[],"retained":[]}
        """);

    assertThrows(
        Exception.class,
        () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
    Files.delete(fixture.manifest());
    assertThrows(
        Exception.class,
        () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
    assertFalse(Files.exists(fixture.archive()));
  }

  @Test
  void emptyCompilationUnitIsNotSuccessfulCompilation() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Files.createDirectories(fixture.repository().resolve("empty-java"));
    String recipe =
        fixture
            .recipe()
            .replace(
                "\"units\": {}",
                """
                "units": {"empty":{"sources":["empty-java"],"classpath":[],"compiler":"release25"}}
                """
                    .strip());
    fixture.write("engine/conformance/jars.json", recipe);

    Exception failure =
        assertThrows(
            Exception.class,
            () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));

    assertTrue(messages(failure).contains("empty"), messages(failure));
    assertFalse(Files.exists(fixture.archive()));
  }

  @Test
  void unknownTransformationsMembersAndRepeatedMembersAreRefused() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    List<String> invalid =
        List.of(
            fixture
                .recipe()
                .replace(
                    "\"transformations\": []",
                    "\"transformations\": [{\"type\":\"not-a-transformation\"}]"),
            fixture.recipe().replace("\"format\": 1", "\"format\": 1, \"ignored\": true"),
            fixture.recipe().replace("\"format\": 1", "\"format\": 1, \"format\": 1"));

    for (String recipe : invalid) {
      fixture.write("engine/conformance/jars.json", recipe);
      assertThrows(
          Exception.class,
          () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()),
          recipe);
      assertFalse(Files.exists(fixture.archive()));
    }
  }

  @Test
  void resourcePathsCannotEscapeOrFollowLinks() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Path resource = fixture.repository().resolve(FixtureJarTestRepository.RESOURCE);
    Path outside = temp.resolve("outside.txt");
    Files.writeString(outside, FixtureJarTestRepository.PAYLOAD, StandardCharsets.UTF_8);
    Files.delete(resource);
    Files.createSymbolicLink(resource, outside);

    assertThrows(
        Exception.class,
        () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
    fixture.write(
        "engine/conformance/jars.json",
        fixture.recipe().replace(FixtureJarTestRepository.RESOURCE, "../outside.txt"));
    assertThrows(
        Exception.class,
        () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
  }

  @Test
  void fixtureLinksRemainLinksIncludingDanglingLinks() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Path site = fixture.repository().resolve("engine/conformance/fixtures/example/site");
    Files.createSymbolicLink(site.resolve("missing.lock"), Path.of("absent.lock"));
    Files.createSymbolicLink(site.resolve("linked-case"), Path.of("case.txt"));

    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());

    Path missing = fixture.output().resolve("example/site/missing.lock");
    Path linked = fixture.output().resolve("example/site/linked-case");
    assertTrue(Files.isSymbolicLink(missing));
    assertTrue(Files.exists(missing, LinkOption.NOFOLLOW_LINKS));
    assertFalse(Files.exists(missing));
    assertEquals(Path.of("absent.lock"), Files.readSymbolicLink(missing));
    assertTrue(Files.isSymbolicLink(linked));
    assertEquals(Path.of("case.txt"), Files.readSymbolicLink(linked));
  }

  @Test
  void ambientAliasesPreserveCanonicalSourceAndOutputIdentity() throws IOException {
    Path physical = Files.createDirectory(temp.resolve("physical"));
    Path alias = Files.createSymbolicLink(temp.resolve("alias"), physical);
    var fixture = new FixtureJarTestRepository(alias);

    FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work());

    assertArrayEquals(
        FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD),
        Files.readAllBytes(fixture.archive()));
    assertTrue(Files.isSymbolicLink(alias));
  }

  @Test
  void canonicalSourceOverlapIsRefusedBeforeCleanupThroughAnAmbientAlias() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Path source = fixture.repository().resolve("engine/conformance/fixtures");
    Path alias = Files.createSymbolicLink(temp.resolve("alias"), source);
    Path caseFile = source.resolve("example/site/case.txt");
    byte[] original = Files.readAllBytes(caseFile);

    IOException failure =
        assertThrows(
            IOException.class,
            () ->
                FixtureJars.materialize(
                    fixture.repository(), alias.resolve("example"), fixture.work()));

    assertTrue(failure.getMessage().contains("overlaps source inputs"), failure.getMessage());
    assertArrayEquals(original, Files.readAllBytes(caseFile));
  }

  @Test
  void ownedDestinationLinksAreRefusedWithoutTouchingTheirTargets() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Path target = Files.createDirectory(temp.resolve("outside"));
    Path marker = Files.writeString(target.resolve("marker"), "untouched", StandardCharsets.UTF_8);
    Files.createSymbolicLink(fixture.output(), target);
    IOException rootFailure =
        assertThrows(
            IOException.class,
            () -> FixtureJars.materialize(fixture.repository(), fixture.output(), fixture.work()));
    assertTrue(rootFailure.getMessage().contains("traverses symlink"), rootFailure.getMessage());
    assertEquals("untouched", Files.readString(marker));

    Path build = fixture.repository().resolve("engine/build");
    Files.createSymbolicLink(build, target);
    IOException boundaryFailure =
        assertThrows(
            IOException.class,
            () ->
                FixtureJars.materialize(
                    fixture.repository(), build.resolve("fixtures"), fixture.work()));
    assertTrue(
        boundaryFailure.getMessage().contains("traverses symlink"), boundaryFailure.getMessage());
    assertEquals("untouched", Files.readString(marker));
  }

  @Test
  void canonicalCompilerAndOutputOverlapIsRefusedThroughAnAmbientAlias() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    Path alias = Files.createSymbolicLink(temp.resolve("alias"), temp);

    IOException failure =
        assertThrows(
            IOException.class,
            () ->
                FixtureJars.materialize(
                    fixture.repository(), fixture.output(), alias.resolve("output/compiler")));

    assertTrue(
        failure.getMessage().contains("output and compiler directories overlap"),
        failure.getMessage());
    assertFalse(Files.exists(fixture.output()));
  }

  @Test
  void inventoryRejectsOmissionsDuplicatesUnknownInputsAndRestoredGeneratedBlobs()
      throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    FixtureJars.validateInventory(fixture.repository());
    String row =
        "{\"path\":\""
            + fixture.jar()
            + "\",\"case\":\"example/site\",\"archive\":\"sample\",\"sha256\":\""
            + FixtureJarTestRepository.digest(
                FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD))
            + "\"}";
    String omitted = fixture.recipe().replaceAll("\"outputs\": \\[[^\\]]*\\]", "\"outputs\": []");
    fixture.write("engine/conformance/jars.json", omitted);
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));

    fixture.write(
        "engine/conformance/jars.json",
        fixture.recipe().replace("\"outputs\": [", "\"outputs\": [" + row + ","));
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));
    fixture.write("engine/conformance/jars.json", fixture.recipe());
    fixture.write("engine/conformance/fixtures/unknown.jar", "unknown input");
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));

    Files.delete(fixture.repository().resolve("engine/conformance/fixtures/unknown.jar"));
    Path restored =
        fixture.repository().resolve("engine/conformance/fixtures").resolve(fixture.jar());
    Files.createDirectories(restored.getParent());
    Files.write(restored, FixtureJarTestRepository.expected(FixtureJarTestRepository.PAYLOAD));
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));
  }

  @Test
  void retainedAndExcludedArtifactBytesCannotBeReplaced() throws IOException {
    var fixture = new FixtureJarTestRepository(temp);
    String hash = FixtureJarTestRepository.digest("not a jar".getBytes(StandardCharsets.UTF_8));
    fixture.write("engine/conformance/fixtures/retained/input.jar", "not a jar");
    fixture.write("engine/gradle/wrapper/gradle-wrapper.jar", "not a jar");
    String retained =
        "{\"path\":\"retained/input.jar\",\"case\":\"retained\",\"sha256\":\""
            + hash
            + "\",\"reason\":\"not a zip\"}";
    fixture.write(
        "engine/conformance/jars.json",
        fixture.recipe().replace("\"retained\": []", "\"retained\": [" + retained + "]"));
    String inventory =
        Files.readString(
            fixture.repository().resolve("engine/conformance/jar-inputs/inventory.json"));
    String more =
        ",{\"path\":\"engine/conformance/fixtures/retained/input.jar\",\"classification\":\"retained\",\"sha256\":\""
            + hash
            + "\",\"reason\":\"not a zip\"},{\"path\":\"engine/gradle/wrapper/gradle-wrapper.jar\",\"classification\":\"excluded\",\"sha256\":\""
            + hash
            + "\",\"reason\":\"bootstrap tool\"}";
    fixture.write(
        "engine/conformance/jar-inputs/inventory.json", inventory.replace("]}", more + "]}"));
    FixtureJars.validateInventory(fixture.repository());

    fixture.write("engine/conformance/fixtures/retained/input.jar", "a replacement");
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));
    fixture.write("engine/conformance/fixtures/retained/input.jar", "not a jar");
    fixture.write("engine/gradle/wrapper/gradle-wrapper.jar", "a replacement");
    assertThrows(Exception.class, () -> FixtureJars.validateInventory(fixture.repository()));
  }

  @Test
  void retainedInventoryRejectsRepairedCrcArchive() throws IOException {
    FixtureJarOracleControls.checkRetainedCrc(temp);
  }

  @Test
  void independentlyCompiledFullInventoriesAgreeAcrossLocalesZonesAndHashSeeds() throws Exception {
    Path evidence =
        Path.of("build/reports/fixture-jars").toAbsolutePath().resolve(temp.getFileName());
    Path english = evidence.resolve("english");
    Path turkish = evidence.resolve("turkish");
    assertFalse(Files.exists(english));
    assertFalse(Files.exists(turkish));

    independentBuild(english, "en", "US", "UTC", "2");
    independentBuild(turkish, "tr", "TR", "Asia/Kolkata", "0");

    Map<String, String> first = outputHashes(english.resolve("fixtures"));
    Map<String, String> second = outputHashes(turkish.resolve("fixtures"));
    assertFalse(first.isEmpty());
    assertEquals(first.keySet(), second.keySet());
    assertEquals(first, second);
    for (String relative : first.keySet()) {
      assertArrayEquals(
          Files.readAllBytes(outputFile(english.resolve("fixtures"), relative)),
          Files.readAllBytes(outputFile(turkish.resolve("fixtures"), relative)),
          relative);
    }
    Files.writeString(
        evidence.resolve("independent-output-hashes.txt"),
        first.toString(),
        StandardCharsets.UTF_8);
  }

  /// Runs a fresh compiler JVM with no shared output tree, class map, Gradle cache or up-to-date
  /// state.
  private void independentBuild(
      Path directory, String language, String country, String zone, String seed) throws Exception {
    Files.createDirectories(directory);
    Path java = Path.of(System.getProperty("java.home"), "bin", "java");
    var command =
        new ArrayList<>(
            List.of(
                java.toString(),
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:hashCode=" + seed,
                "-Duser.language=" + language,
                "-Duser.country=" + country,
                "-Duser.timezone=" + zone,
                "-cp",
                System.getProperty("assembly.fixtureBuilderClasspath"),
                FixtureJars.class.getName(),
                REPOSITORY.toString(),
                directory.resolve("fixtures").toString(),
                directory.resolve("compiler").toString()));
    Path log = directory.resolve("build.log");
    Files.writeString(
        directory.resolve("command.txt"), String.join(" ", command) + "\n", StandardCharsets.UTF_8);

    Process process =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    boolean finished = process.waitFor(300, TimeUnit.SECONDS);
    if (!finished) {
      process.destroyForcibly();
    }
    assertTrue(finished, "isolated fixture build timed out: " + log);
    assertEquals(0, process.exitValue(), () -> read(log));
    assertTrue(
        Files.isDirectory(directory.resolve("compiler")), "no independent compiler work tree");
  }

  /// Checks every declared final archive against its literal digest and records its actual bytes.
  private static Map<String, String> outputHashes(Path root) throws IOException {
    JsonNode manifest =
        JSON.readTree(Files.readAllBytes(REPOSITORY.resolve("engine/conformance/jars.json")));
    var hashes = new TreeMap<String, String>();
    for (JsonNode row : manifest.path("outputs")) {
      String relative = row.path("path").asString();
      byte[] bytes = Files.readAllBytes(outputFile(root, relative));
      String actual = FixtureJarTestRepository.digest(bytes);
      assertEquals(row.path("sha256").asString(), actual, relative);
      assertFalse(hashes.containsKey(relative), "repeated declared output: " + relative);
      hashes.put(relative, actual);
    }
    JsonNode inventory =
        JSON.readTree(
            Files.readAllBytes(REPOSITORY.resolve("engine/conformance/jar-inputs/inventory.json")));
    var declared = new TreeMap<String, String>();
    for (JsonNode row : inventory.path("artifacts")) {
      if (row.path("classification").asString().equals("generated")) {
        String path = row.path("path").asString();
        String relative =
            path.startsWith("engine/conformance/fixtures/")
                ? path.substring("engine/conformance/fixtures/".length())
                : path;
        declared.put(relative, row.path("sha256").asString());
      }
    }
    assertEquals(declared, hashes, "every independent inventory output must be materialized");
    return hashes;
  }

  private static Path outputFile(Path root, String relative) {
    return relative.startsWith(RESOURCE_PREFIX)
        ? root.resolveSibling("test-resources")
            .resolve(relative.substring(RESOURCE_PREFIX.length()))
        : root.resolve(relative);
  }

  private static String messages(Throwable failure) {
    var messages = new StringBuilder();
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      messages.append(cause.getMessage()).append('\n');
    }
    return messages.toString();
  }

  private static String read(Path path) {
    try {
      return Files.readString(path, StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }
}
