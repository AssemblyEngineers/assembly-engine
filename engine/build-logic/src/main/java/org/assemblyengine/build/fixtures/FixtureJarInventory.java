package org.assemblyengine.build.fixtures;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Node;

/// Checks the separately reviewed complete source-artifact partition against the build recipes.
final class FixtureJarInventory {
  private static final String FIXTURES = "engine/conformance/fixtures/";
  private static final String RESOURCES = "engine/engine/src/test/resources/";

  private FixtureJarInventory() {}

  /// Source-reproducible jars must be absent after cutover, while intentional inputs remain exact.
  static void validate(Path repository) throws IOException {
    FixtureJarManifest manifest =
        FixtureJarManifest.read(FixtureJars.input(repository, "engine/conformance/jars.json"));
    var root =
        FixtureJarManifest.readJson(
            FixtureJars.input(repository, "engine/conformance/jar-inputs/inventory.json"));
    root.members(Set.of("format", "artifacts"), Set.of());
    root.get("format").integer(1, 1);
    var expected = expected(manifest);
    var catalog = new LinkedHashSet<String>();
    // A row's identity and source must be valid before later rows or coverage can be judged.
    for (Node row : root.get("artifacts").array()) {
      Artifact artifact = readArtifact(row);
      if (!catalog.add(artifact.path()))
        throw row.error("duplicate artifact path " + artifact.path());
      validateClassification(row, artifact, expected.get(artifact.path()));
      validateSource(repository, row, artifact);
    }
    validateCoverage(repository, root, expected.keySet(), catalog);
  }

  private static Artifact readArtifact(Node row) throws IOException {
    row.members(Set.of("path", "classification", "sha256", "reason"), Set.of());
    String path = row.get("path").path();
    String reason = row.get("reason").nonempty();
    Classification classification =
        switch (row.get("classification").text()) {
          case "generated" -> Classification.GENERATED;
          case "retained" -> Classification.RETAINED;
          case "excluded" -> Classification.EXCLUDED;
          default -> throw row.error("unknown artifact classification");
        };
    if (!path.endsWith(".jar")) throw row.error("inventory artifact is not a jar");
    return new Artifact(path, new Pin(classification, row.get("sha256").digest()), reason);
  }

  private static void validateClassification(Node row, Artifact artifact, Pin declared)
      throws IOException {
    String path = artifact.path();
    if (artifact.pin().classification() == Classification.EXCLUDED) {
      if (path.startsWith(FIXTURES) || path.startsWith(RESOURCES) || declared != null) {
        throw row.error("fixture artifact cannot be excluded: " + path);
      }
    } else if (!artifact.pin().equals(declared)) {
      throw row.error("artifact classification or SHA-256 differs from recipe: " + path);
    }
  }

  private static void validateSource(Path repository, Node row, Artifact artifact)
      throws IOException {
    String path = artifact.path();
    if (artifact.pin().classification() == Classification.GENERATED) {
      if (Files.exists(repository.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
        throw row.error("source-generated blob must be removed: " + path);
      }
      return;
    }
    Path source = FixtureJars.input(repository, path);
    if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
      throw row.error("retained or excluded artifact is not a regular file: " + path);
    }
    if (!FixtureJars.digest(Files.readAllBytes(source)).equals(artifact.pin().sha256())) {
      throw row.error(
          "retained or excluded bytes changed: " + path + " (" + artifact.reason() + ")");
    }
  }

  private static void validateCoverage(
      Path repository, Node root, Set<String> expected, Set<String> catalog) throws IOException {
    if (catalog.isEmpty()) throw root.error("empty artifact inventory");
    if (!catalog.containsAll(expected)) {
      Set<String> missing = new LinkedHashSet<>(expected);
      missing.removeAll(catalog);
      throw root.error("recipes are missing from reviewed inventory: " + missing);
    }
    for (String path : sourceJars(repository)) {
      if (!catalog.contains(path)) throw root.error("unclassified source jar " + path);
    }
  }

  /// Converts fixture-relative paths once so catalog and recipe comparisons use one identity space.
  private static Map<String, Pin> expected(FixtureJarManifest manifest) throws IOException {
    var result = new LinkedHashMap<String, Pin>();
    for (var row : manifest.outputs()) {
      String path = FixtureJars.sourcePath(row.path());
      if (result.putIfAbsent(path, new Pin(Classification.GENERATED, row.sha256())) != null)
        throw new IOException("duplicate recipe output " + path);
    }
    for (var row : manifest.retained()) {
      String path = FIXTURES + row.path();
      if (result.putIfAbsent(path, new Pin(Classification.RETAINED, row.sha256())) != null)
        throw new IOException("overlapping or duplicate retained recipe " + path);
    }
    return result;
  }

  /// Scans declared artifact namespaces without following fixture links or inspecting tool caches.
  private static Set<String> sourceJars(Path repository) throws IOException {
    Set<String> jars = new LinkedHashSet<>();
    for (String namespace :
        Set.of(
            "engine/conformance/fixtures",
            "engine/engine/src/test/resources",
            "engine/packs",
            "engine/gradle/wrapper",
            "engine/conformance/jar-inputs")) {
      Path root = repository.resolve(namespace);
      if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) continue;
      FixtureJars.input(repository, namespace);
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes)
                throws IOException {
              if (!attributes.isRegularFile()) return FileVisitResult.CONTINUE;
              String relative =
                  repository.relativize(path).toString().replace(File.separatorChar, '/');
              if (namespace.equals("engine/conformance/jar-inputs")
                  && (relative.endsWith(".jar") || relative.endsWith(".class"))) {
                throw new IOException("compiled artifact in fixture recipe resources: " + relative);
              }
              if (relative.endsWith(".jar")) jars.add(relative);
              return FileVisitResult.CONTINUE;
            }
          });
    }
    return jars;
  }

  /// Every catalog row has exactly one treatment, with no implicit kept category.
  private enum Classification {
    GENERATED,
    RETAINED,
    EXCLUDED
  }

  /// Recipe and catalog agree on the treatment and digest even when their explanations differ.
  private record Pin(Classification classification, String sha256) {}

  private record Artifact(String path, Pin pin, String reason) {}
}
