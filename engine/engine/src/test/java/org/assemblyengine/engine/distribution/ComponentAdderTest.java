package org.assemblyengine.engine.distribution;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.command.ComponentsAdded;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a run of `ae component add` does to the site beyond what the conformance cases show:
/// that a run which adds nothing leaves `ae.lock` as it was whatever its layout, and that a refused
/// run stores no jar.
class ComponentAdderTest {
  private static final Path JARS =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "distribution",
          "base",
          "served",
          "components");
  private static final String BEDROCK =
      "sha256:b0538aa37b6e68717365c117b58fc5cd5403df42b7bbc077ef9f114af51d76c8";
  private static final String LEFT =
      "7d2d8994dafc80483d333127de5a7c33d43d0e130c27ef9b4443200e4de907e0";
  private static final String BEDROCK_DIGEST = BEDROCK.substring("sha256:".length());

  @TempDir Path site;

  private Outcome<ComponentsAdded> add(String... files) throws IOException {
    return new ComponentAdder(site, Duration.ofSeconds(1))
        .add(new ComponentSource.Files(List.of(files)));
  }

  private void give(String name, String digest) throws IOException {
    Files.copy(JARS.resolve(digest + ".jar"), site.resolve(name));
  }

  // A lock a person wrote in a layout of their own is the lock of the site until a run changes it.
  @Test
  void aRunThatAddsNothingLeavesALockInAnotherLayoutAsItWas() throws IOException {
    give("bedrock.jar", BEDROCK_DIGEST);
    Files.createDirectories(site.resolve(".ae/components"));
    Files.copy(
        JARS.resolve(BEDROCK_DIGEST + ".jar"),
        site.resolve(".ae/components/" + BEDROCK_DIGEST + ".jar"));
    byte[] lock =
        ("{\"libraries\":{},\"components\":{\"fixture.bedrock\":\"" + BEDROCK + "\"}}")
            .getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve("ae.lock"), lock);

    var outcome = add("bedrock.jar");

    var done = assertInstanceOf(Outcome.Done.class, outcome);
    assertEquals(
        new ComponentsAdded(List.of(new ComponentsAdded.Met.Unchanged("fixture.bedrock"))),
        done.value());
    assertArrayEquals(lock, Files.readAllBytes(site.resolve("ae.lock")));
  }

  // The registry's own check of the parts of a jar applies to a jar being added: an entry under
  // the directory of the parts that no member of component.json declares is refused with its
  // finding, and `add` has no check of its own.
  @Test
  void aJarWithAnUndeclaredPartIsRefusedWithTheRegistrysFinding() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var in = new ZipInputStream(Files.newInputStream(JARS.resolve(BEDROCK_DIGEST + ".jar")));
        var out = new ZipOutputStream(bytes)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        in.transferTo(out);
        out.closeEntry();
      }
      out.putNextEntry(new ZipEntry("META-INF/assembly/authoring.jar"));
      out.write(1);
      out.closeEntry();
    }
    Files.write(site.resolve("parts.jar"), bytes.toByteArray());

    var refused = assertInstanceOf(Outcome.Refused.class, add("parts.jar"));

    var finding = (Finding) refused.findings().getFirst();
    assertEquals("AE8021", finding.code().text());
    assertEquals(Cause.UNDECLARED_PART, finding.cause());
    assertFalse(Files.exists(site.resolve("ae.lock")));
  }

  // The jar of this component requires a component the lock lacks, so the new lock would not load.
  @Test
  void aRefusedRunStoresNoJarAndWritesNoLock() throws IOException {
    give("left.jar", LEFT);

    var outcome = add("left.jar");

    assertInstanceOf(Outcome.Refused.class, outcome);
    assertFalse(Files.exists(site.resolve("ae.lock")));
    try (Stream<Path> walk = Files.walk(site)) {
      assertTrue(
          walk.noneMatch(path ->
              path.getFileName().toString().endsWith(".jar")
                  && !path.equals(site.resolve("left.jar"))));
    }
  }
}
