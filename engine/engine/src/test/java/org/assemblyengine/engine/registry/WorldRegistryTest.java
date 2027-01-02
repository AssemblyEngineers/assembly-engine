package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.distribution.ComponentAdder;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The world lock alone selects archives and libraries, independently of the assembly name.
class WorldRegistryTest {
  @TempDir Path root;

  @BeforeEach
  void world() throws IOException {
    write("world.ae", "world hall { format = 2 language = 1 }");
    write(
        "bay/assembly.ae",
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    write("ae.lock", "stray");
    write("bay/ae.lock", "stray");
  }

  private void write(String path, String text) throws IOException {
    Path target = root.resolve(path);
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }

  @Test
  void installsAComponentAndReopensItsRetainedLibraryFromTheWorld() throws IOException {
    Path jar =
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "distribution",
            "base",
            "served",
            "components",
            "ae84357961313b6b0ac3b25fbfc26536b48012f9fb9dffae44679dca13066036.jar");
    Files.copy(jar, root.resolve("sample.jar"));
    var layout = WorldLayout.open(root);
    var adder = new ComponentAdder(layout, Duration.ofSeconds(1));
    var request = new ComponentSource.Files(List.of("sample.jar"));
    assertTrue(adder.add(request, _ -> Optional.empty()) instanceof Outcome.Done<?>);
    assertTrue(adder.add(request, _ -> Optional.empty()) instanceof Outcome.Done<?>);
    assertTrue(Files.exists(root.resolve("world.lock")));
    assertTrue(Files.exists(root.resolve(".ae-world/components").resolve(jar.getFileName())));
    assertTrue(Files.notExists(root.resolve(".ae")));
    assertEquals("stray", Files.readString(root.resolve("ae.lock")));
    var paths = LockedLibraries.paths(layout).orElseThrow();
    assertEquals(1, paths.size());
    assertTrue(paths.getFirst().startsWith(".ae-world/libraries/"));
    assertTrue(Files.isDirectory(root.resolve(paths.getFirst())));
    assertTrue(ComponentRegistry.read(layout) instanceof Outcome.Done<?>);
    var result = new Engine(layout).compileForEditor(EditorInputs.NONE, Map.of());
    var capture = result.bound().orElseThrow().registeredLoad().orElseThrow();
    var metadata = result.metadata().orElseThrow();
    assertTrue(ComponentRegistry.checkedGeneration(capture, metadata.libraries()).isPresent());
    Engine.verifyGuardedComponents(layout, result);
    Files.delete(root.resolve(".ae-world/components").resolve(jar.getFileName()));
    assertThrows(
        IllegalArgumentException.class, () -> Engine.verifyGuardedComponents(layout, result));
  }

  @Test
  void addingAnInvalidArchiveOnlyTakesTheWorldComponentLock() throws IOException {
    write("part.jar", "incomplete");
    var layout = WorldLayout.open(root);
    var adder = new ComponentAdder(layout, Duration.ofSeconds(1));
    var outcome = adder.add(new ComponentSource.Files(List.of("part.jar")), _ -> Optional.empty());
    assertTrue(outcome instanceof Outcome.Refused<?>);
    assertTrue(Files.exists(root.resolve(".ae-world/components.lock")));
    assertTrue(Files.notExists(root.resolve(".ae/components.lock")));
    assertTrue(Files.notExists(root.resolve("world.lock")));
    assertEquals("stray", Files.readString(root.resolve("ae.lock")));
    assertEquals("stray", Files.readString(root.resolve("bay/ae.lock")));
  }

  @Test
  void neverFallsBackToAnOldLockOrArchive() throws IOException {
    var layout = WorldLayout.open(root);
    assertTrue(ComponentRegistry.load(layout) instanceof Outcome.Done<Loaded>);
    assertTrue(ComponentRegistry.read(layout) instanceof Outcome.Done<?>);
    var jar = Fingerprint.of("archive".getBytes(StandardCharsets.UTF_8));
    write(
        "world.lock",
        "{\"components\":{\"fixture.parts\":\"" + jar.text() + "\"},\"libraries\":{}}");
    write(".ae/components/" + jar.digits() + ".jar", "archive");
    String path = ".ae-world/components/" + jar.digits() + ".jar";
    assertEquals(java.util.Set.of(path), LockedJars.read(layout).absent());
    var refusal = (Outcome.Refused<Loaded>) ComponentRegistry.load(layout);
    assertEquals(new Place.WholeFile(path), refusal.findings().getFirst().place());
    var packs = (Outcome.Refused<?>) ComponentRegistry.read(layout);
    assertEquals(new Place.WholeFile(path), packs.findings().getFirst().place());
    write(path, "archive");
    assertArrayEquals(
        "archive".getBytes(StandardCharsets.UTF_8), LockedJars.read(layout).jars().get(path));
    assertTrue(ComponentRegistry.load(layout) instanceof Outcome.Refused<Loaded>);
  }

  @Test
  void keepsTheLibraryFingerprintAndOriginalDesignSpelling() throws IOException {
    String descriptor = "{\"uses\":[]}";
    String design = "cells part {}";
    var files =
        new TreeMap<>(
            Map.of(
                "library.json", Fingerprint.of(descriptor.getBytes(StandardCharsets.UTF_8)),
                "site.ae", Fingerprint.of(design.getBytes(StandardCharsets.UTF_8))));
    var digest = Library.fingerprint(files);
    String path = ".ae-world/libraries/" + digest.digits();
    write(
        "world.lock",
        "{\"components\":{},\"libraries\":{\"fixture.parts\":\"" + digest.text() + "\"}}");
    write(path + "/library.json", descriptor);
    write(path + "/site.ae", design);
    var layout = WorldLayout.open(root);
    assertEquals(List.of(path), LockedLibraries.paths(layout).orElseThrow());
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(layout)).value();
    assertEquals(path, loaded.kinds().libraryIds().get("fixture.parts"));
    assertTrue(ComponentRegistry.read(layout) instanceof Outcome.Done<?>);
    write(path + "/site.ae", design + "\n");
    assertTrue(ComponentRegistry.load(layout) instanceof Outcome.Refused<Loaded>);
  }
}
