package org.assemblyengine.build.vanilla;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Copies the real vanilla block pack into a throwaway repository, and checks that
/// `vanillaPackCheck` passes on it, fails on a jar that is not the generator's output and on a
/// source that disagrees with the registry dump, and that `vanillaPackGenerate` repairs the jar.
class VanillaPackGateTest {
  private static final Path REPOSITORY =
      Path.of(System.getProperty("assembly.engineDir")).getParent();

  @TempDir Path temp;

  @Test
  void theRepositoryPackPasses() {
    var build = new NestedBuild(temp);
    copyPack();

    BuildResult result = build.succeeds("vanillaPackCheck");

    assertEquals(TaskOutcome.SUCCESS, result.task(":vanillaPackCheck").getOutcome());
  }

  @Test
  void aJarThatIsNotTheGeneratorsOutputFailsTheBuildAndGeneratingRepairsIt() throws IOException {
    var build = new NestedBuild(temp);
    copyPack();
    Path jar = temp.resolve(VanillaPack.JAR);
    byte[] bytes = Files.readAllBytes(jar);
    bytes[bytes.length / 2] ^= 1;
    Files.write(jar, bytes);

    String output = build.fails("vanillaPackCheck").getOutput();

    assertTrue(
        output.contains(
            VanillaPack.JAR + ":0: is not what the generator writes for " + VanillaPack.SOURCE),
        output);

    build.succeeds("vanillaPackGenerate");

    build.succeeds("vanillaPackCheck");
    assertArrayEquals(
        Files.readAllBytes(REPOSITORY.resolve(VanillaPack.JAR)), Files.readAllBytes(jar));
  }

  @Test
  void aSourceThatDisagreesWithTheRegistryDumpFailsTheBuildAtItsLine() throws IOException {
    var build = new NestedBuild(temp);
    copyPack();
    Path source = temp.resolve(VanillaPack.SOURCE);
    String text = Files.readString(source, StandardCharsets.UTF_8);
    String mutated =
        text.replace("wall minecraft:andesite_wall\n", "wall minecraft:andesite_wal\n");
    assertTrue(!mutated.equals(text), "the mutation changed nothing");
    Files.writeString(source, mutated, StandardCharsets.UTF_8);

    String output = build.fails("vanillaPackCheck").getOutput();

    assertTrue(output.contains(VanillaPack.SOURCE + ":"), output);
    assertTrue(
        output.contains(
            "minecraft:andesite_wal is no block of the registry dump " + VanillaPack.REGISTRY),
        output);
    assertTrue(
        output.contains(
            "minecraft:andesite_wall has the properties and values of a wall in "
                + VanillaPack.REGISTRY
                + " and is not listed"),
        output);
  }

  @Test
  void aPhysicsSourceThatDisagreesWithTheRegistryDumpFailsTheBuildAtItsLine() throws IOException {
    var build = new NestedBuild(temp);
    copyPack();
    Path source = temp.resolve(VanillaPack.SOURCE);
    String text = Files.readString(source, StandardCharsets.UTF_8);
    String mutated =
        text.replace("log minecraft:oak_log\n", "log minecraft:oak_lo\n")
            .replace("leaf minecraft:oak_leaves\n", "");
    assertTrue(
        mutated.length() == text.length() - 1 - "leaf minecraft:oak_leaves\n".length(),
        "the mutation changed something else");
    Files.writeString(source, mutated, StandardCharsets.UTF_8);
    int line = mutated.lines().toList().indexOf("log minecraft:oak_lo") + 1;

    String output = build.fails("vanillaPackCheck").getOutput();

    assertTrue(
        output.contains(
            VanillaPack.SOURCE
                + ":"
                + line
                + ": minecraft:oak_lo is no block of the registry dump "
                + VanillaPack.REGISTRY),
        output);
    assertTrue(
        output.contains(
            VanillaPack.SOURCE
                + ":0: minecraft:oak_leaves has the properties and values of a leaf in "
                + VanillaPack.REGISTRY
                + " and is not listed"),
        output);
  }

  @Test
  void aBlockThatRaisesAPostTheDumpLacksFailsTheBuildAtItsLine() throws IOException {
    var build = new NestedBuild(temp);
    copyPack();
    Path source = temp.resolve(VanillaPack.SOURCE);
    String text = Files.readString(source, StandardCharsets.UTF_8);
    String mutated =
        text.replace("raises_post minecraft:tripwire\n", "raises_post minecraft:tripwir\n");
    assertTrue(mutated.length() == text.length() - 1, "the mutation changed something else");
    Files.writeString(source, mutated, StandardCharsets.UTF_8);
    int line = mutated.lines().toList().indexOf("raises_post minecraft:tripwir") + 1;

    String output = build.fails("vanillaPackCheck").getOutput();

    assertTrue(
        output.contains(
            VanillaPack.SOURCE
                + ":"
                + line
                + ": minecraft:tripwir is no block of the registry dump "
                + VanillaPack.REGISTRY),
        output);
  }

  // The gate reads three files and declares them, so a run on an unchanged pack is skipped, a run
  // after any of them changed is not, and a failed gate fails again until its pack is repaired.
  @Test
  void theGateIsUpToDateOnAPassedPackAndRerunsAfterAnyFileChangesOrAFailure() throws IOException {
    var build = new NestedBuild(temp);
    copyPack();
    String task = ":vanillaPackCheck";

    assertEquals(
        TaskOutcome.SUCCESS,
        build.succeeds("vanillaPackCheck").task(task).getOutcome(),
        "the first run");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds("vanillaPackCheck").task(task).getOutcome(),
        "a run with nothing changed");

    // A comment of the source changes no block, so the pack still passes, but the input changed.
    Path source = temp.resolve(VanillaPack.SOURCE);
    Files.writeString(
        source,
        Files.readString(source, StandardCharsets.UTF_8) + "# a note\n",
        StandardCharsets.UTF_8);
    assertEquals(
        TaskOutcome.SUCCESS,
        build.succeeds("vanillaPackCheck").task(task).getOutcome(),
        "a run after the source changed");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds("vanillaPackCheck").task(task).getOutcome(),
        "a second run after it");

    Path jar = temp.resolve(VanillaPack.JAR);
    byte[] bytes = Files.readAllBytes(jar);
    bytes[bytes.length / 2] ^= 1;
    Files.write(jar, bytes);

    for (String run : new String[] {"the first run after the break", "a run after the failure"}) {
      assertEquals(
          TaskOutcome.FAILED, build.fails("vanillaPackCheck").task(task).getOutcome(), run);
    }

    bytes[bytes.length / 2] ^= 1;
    Files.write(jar, bytes);
    // Either outcome is right: the gate passed on exactly these bytes before, so Gradle may skip
    // it.
    TaskOutcome restored = build.succeeds("vanillaPackCheck").task(task).getOutcome();
    assertTrue(
        restored == TaskOutcome.SUCCESS || restored == TaskOutcome.UP_TO_DATE,
        "a run after the jar was put back: " + restored);
  }

  @Test
  void aMissingPackFailsTheBuildNamingEachFile() {
    var build = new NestedBuild(temp);
    Path directory = temp.resolve(VanillaPack.DIRECTORY);
    try {
      Files.createDirectories(directory);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }

    String output = build.fails("vanillaPackCheck").getOutput();

    assertTrue(output.contains(VanillaPack.SOURCE + ":0: is missing"), output);
    assertTrue(output.contains(VanillaPack.REGISTRY + ":0: is missing"), output);
    assertTrue(output.contains(VanillaPack.JAR + ":0: is missing"), output);
  }

  private void copyPack() {
    try {
      for (String name :
          new String[] {"source.txt", "registry-1.20.1.json", "vanilla-1.20.1.jar"}) {
        Path target = temp.resolve(VanillaPack.DIRECTORY).resolve(name);
        Files.createDirectories(target.getParent());
        Files.copy(REPOSITORY.resolve(VanillaPack.DIRECTORY).resolve(name), target);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
