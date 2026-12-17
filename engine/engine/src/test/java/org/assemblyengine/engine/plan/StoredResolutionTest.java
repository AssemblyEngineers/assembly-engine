package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.store.StoredKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Judges selectors of stored files as an editor's context change does, before compiling.
class StoredResolutionTest {
  private static final Path ONE_BOX =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";

  @TempDir Path site;

  @Test
  void resolvesAPrefixToTheWholeDigestOfTheOneStoredFile() throws Exception {
    copyRegistry();

    assertEquals(
        new StoredResolution.Resolved(REGISTRY, ".ae/registry/" + REGISTRY + ".json"),
        Planner.resolve(site, StoredKind.REGISTRY, new DigestPrefix("0fd2")));
  }

  @Test
  void anAmbiguousPrefixListsEveryCandidateInCodePointOrderAndPicksNone() throws Exception {
    copyRegistry();
    Path other = site.resolve(".ae/registry/0fd2" + "f".repeat(60) + ".json");
    Files.writeString(other, "{}", StandardCharsets.UTF_8);

    assertEquals(
        new StoredResolution.Rejected(Cause.AMBIGUOUS, List.of(REGISTRY, "0fd2" + "f".repeat(60))),
        Planner.resolve(site, StoredKind.REGISTRY, new DigestPrefix("0fd2")));
  }

  @Test
  void anUnknownPrefixHasNoCandidates() throws Exception {
    copyRegistry();

    assertEquals(
        new StoredResolution.Rejected(Cause.UNKNOWN, List.of()),
        Planner.resolve(site, StoredKind.SNAPSHOT, new DigestPrefix("ffff")));
  }

  private void copyRegistry() throws Exception {
    Path target = site.resolve(".ae/registry/" + REGISTRY + ".json");
    Files.createDirectories(target.getParent());
    Files.copy(ONE_BOX.resolve(".ae/registry/" + REGISTRY + ".json"), target);
  }
}
