package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorCapture;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What an editor compile would read, captured from files alone: the identity records the compile
/// itself captures, the effective sources with nothing a check finds, and no component's code run.
class EditorCaptureTest {
  private static final Path TIME_LIMITS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-time-limits");
  private static final EditorInputs STORED =
      new EditorInputs(
          Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("505d")));

  @TempDir Path site;

  /// Copies a directory with its hidden files over what `to` holds.
  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  /// A site whose lock names a component jar, with its stored snapshot and registry dump, a data
  /// file, and one element whose lowering ends.
  private void slabSite() throws IOException {
    copy(TIME_LIMITS.resolve("base").resolve("site"), site);
    Files.copy(
        TIME_LIMITS.resolve("timed-out").resolve("site").resolve("ok.ae"), site.resolve("ok.ae"));
    Files.createDirectories(site.resolve("data"));
    Files.write(site.resolve("data/x.bin"), new byte[] {1, 2, 3});
  }

  @Test
  void theCaptureGivesTheIdentityRecordsAndSourcesTheCompileCaptures() throws Exception {
    slabSite();
    var engine = new Engine(site);
    // An open buffer: its text is the effective source, and its disk bytes are recorded too.
    byte[] buffer =
        (Files.readString(site.resolve("ok.ae")) + "\n").getBytes(StandardCharsets.UTF_8);
    var buffers = Map.of("ok.ae", buffer);

    EditorResult compiled = engine.compileForEditor(STORED, buffers);
    EditorCapture captured = engine.captureForEditor(STORED, buffers);

    assertEquals(compiled.inputs().orElseThrow(), captured.inputs());
    assertTrue(captured.inputs().stream().anyMatch(input -> input.kind().equals("jar")));
    assertTrue(captured.inputs().stream().anyMatch(input -> input.kind().equals("disk")));
    assertTrue(captured.inputs().stream().anyMatch(input -> input.kind().equals("snapshot")));
    EditorResult parsed = captured.parsed();
    assertEquals(compiled.registryInputs(), parsed.registryInputs());
    assertEquals(compiled.sources().keySet(), parsed.sources().keySet());
    assertArrayEquals(buffer, parsed.sources().get("ok.ae").bytes());
    assertEquals(List.of(), parsed.findings());
    assertTrue(parsed.metadata().isEmpty() && parsed.bound().isEmpty());
  }

  @Test
  void aSolverStoreIsNeitherCapturedNorWatchedEvenWhenItContainsDesignLikeNames()
      throws IOException {
    slabSite();
    var engine = new Engine(site);
    var first = engine.captureForEditor(STORED, Map.of());

    var store = Files.createDirectories(site.resolve("data/stores/fixture.test"));
    var file = Files.writeString(store.resolve("scratch.ae"), "not a design");
    var after = engine.captureForEditor(STORED, Map.of());

    assertEquals(first.inputs(), after.inputs());
    assertEquals(first.parsed().sources().keySet(), after.parsed().sources().keySet());
    assertEquals(first.parsed().findings(), after.parsed().findings());
    assertEquals(Optional.empty(), engine.editorWatchedPath(file));
  }

  @Test
  void aJarTheLockNamesAndTheSiteLacksIsRecordedAbsentAsTheCompileRecordsIt() throws Exception {
    slabSite();
    try (Stream<Path> jars = Files.list(site.resolve(".ae/components"))) {
      for (Path jar : jars.toList()) {
        Files.delete(jar);
      }
    }
    var engine = new Engine(site);

    EditorResult compiled = engine.compileForEditor(EditorInputs.NONE, Map.of());
    EditorCapture captured = engine.captureForEditor(EditorInputs.NONE, Map.of());

    assertEquals(compiled.registryInputs(), captured.parsed().registryInputs());
    assertTrue(
        captured.inputs().stream()
            .anyMatch(input -> input.kind().equals("jar") && input.digest().isEmpty()));
  }

  @Test
  void aFormRefusalStillRetainsTheBindingWithoutLowering() throws Exception {
    copy(Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box"), site);
    Files.writeString(
        site.resolve("floor.ae"),
        "cells floor { box = { min = [-1, 0, 0] max = [0, 0, 0] } block = \"minecraft:stone\" }");

    EditorResult result = new Engine(site).compileForEditor(EditorInputs.NONE, Map.of());

    var bound = result.bound().orElseThrow();
    assertTrue(
        result.findings().stream()
            .anyMatch(finding -> finding.standing() != Finding.Standing.WARNING));
    assertTrue(bound.design().isEmpty());
    assertTrue(bound.elements().getFirst().cells().isEmpty());
    assertTrue(bound.elements().getFirst().members().containsKey("box"));
  }

  @Test
  void theCaptureRunsNoComponentCode() throws Exception {
    // The spin element's lowerer never returns, so a capture that ran a lowerer would not end.
    copy(TIME_LIMITS.resolve("base").resolve("site"), site);
    copy(TIME_LIMITS.resolve("timed-out").resolve("site"), site);
    var engine = new Engine(site);

    Set<String> sources =
        Objects.requireNonNull(
            assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> engine.captureForEditor(STORED, Map.of()).parsed().sources().keySet()));

    assertTrue(sources.contains("stuck.ae"), sources.toString());
  }
}
