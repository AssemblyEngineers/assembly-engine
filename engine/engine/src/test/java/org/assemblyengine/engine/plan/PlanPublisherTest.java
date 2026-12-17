package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Pins how a plan directory is published: directly in `.ae/plans/` under its id, whole or not at
/// all, and verified instead of rewritten when it is already there. The files and directories it
/// writes get the permissions the umask gives a file or directory made plainly.
class PlanPublisherTest {
  private static final Fingerprint FIRST = Fingerprint.of(bytes("first snapshot"));
  private static final Fingerprint LATER = Fingerprint.of(bytes("later snapshot"));
  private static final Fingerprint BUILD = Fingerprint.of(bytes("first build"));
  private static final String MANIFEST =
      """
      {"blocking":false,"info":{"engine":{"build":"%s"},"snapshot":"%s"},"plan_id":"p-0123456789abcdef"}
      """
          .strip()
          .formatted(BUILD, FIRST);
  private static final byte[] PROTECTIONS = bytes("{\"protections\":[],\"site\":\"hall\"}");

  @TempDir Path site;

  private static PlanFiles.Built plan() {
    return plan(MANIFEST, FIRST);
  }

  private static PlanFiles.Built plan(String manifest, Fingerprint snapshot) {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("manifest.json", bytes(manifest));
    files.put("registry.json", bytes("{\"registry\":1}"));
    files.put("cells/c.0.0.json", bytes("cells"));
    return new PlanFiles.Built("p-0123456789abcdef", files, List.of(), Set.of(), snapshot);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private Planned publish(PlanFiles.Built plan) throws EngineIoException {
    return new PlanPublisher(site).publish(plan, PROTECTIONS);
  }

  private static List<String> names(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.map(path -> path.getFileName().toString()).sorted().toList();
    }
  }

  private static List<String> listing(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      return walk.map(path -> directory.relativize(path).toString()).sorted().toList();
    }
  }

  @Test
  void writesTheFilesOfThePlanUnderItsIdAndNothingElse() throws IOException {
    Planned published = publish(plan());
    String path = published.path();

    assertEquals(".ae/plans/p-0123456789abcdef", path);
    assertEquals(Optional.of(new Planned.Publication(FIRST, FIRST)), published.publication());

    Path directory = site.resolve(path);

    assertArrayEquals(bytes("cells"), Files.readAllBytes(directory.resolve("cells/c.0.0.json")));
    assertArrayEquals(bytes(MANIFEST), Files.readAllBytes(directory.resolve("manifest.json")));
    assertArrayEquals(PROTECTIONS, Files.readAllBytes(site.resolve(ProtectionsFile.PATH)));
    assertEquals(
        List.of("", "cells", "cells/c.0.0.json", "manifest.json", "registry.json"),
        listing(directory));
    // The temporary directory the plan was written in has been moved away.
    assertEquals(List.of("p-0123456789abcdef"), names(site.resolve(".ae/plans")));
  }

  // The JVM cannot set the umask, so every file and directory of the plan is compared
  // with a file or directory created plainly beside it, which the umask decides.
  @Test
  void thePlanHasTheModeOfFilesAndDirectoriesCreatedPlainlyBesideIt() throws IOException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));

    Path plans = site.resolve(".ae/plans");
    String path = publish(plan()).path();

    Path directory = site.resolve(path);
    Path plainFile = Files.createFile(plans.resolve("plain-file"));
    Path plainDirectory = Files.createDirectory(plans.resolve("plain-directory"));
    // Under an owner-only umask a plain file looks like a temporary one and shows nothing.
    assumeFalse(
        Files.getPosixFilePermissions(plainFile)
            .equals(PosixFilePermissions.fromString("rw-------")));

    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path stored : walk.toList()) {
        assertEquals(
            Files.getPosixFilePermissions(Files.isDirectory(stored) ? plainDirectory : plainFile),
            Files.getPosixFilePermissions(stored),
            directory.relativize(stored).toString());
      }
    }
  }

  @Test
  void aPlanThatIsAlreadyThereIsVerifiedAndLeftAsItIsWithWhatItsIrAndRendersHold()
      throws IOException {
    publish(plan());
    Path directory = site.resolve(".ae/plans/p-0123456789abcdef");
    Files.createDirectories(directory.resolve("ir"));
    Files.createDirectories(directory.resolve("renders"));
    Files.writeString(directory.resolve("ir/stage.txt"), "dump", StandardCharsets.UTF_8);
    Files.writeString(directory.resolve("renders/top.png"), "png", StandardCharsets.UTF_8);

    String path = publish(plan()).path();

    assertEquals(".ae/plans/p-0123456789abcdef", path);

    assertEquals(
        "dump", Files.readString(directory.resolve("ir/stage.txt"), StandardCharsets.UTF_8));
    assertEquals(
        "png", Files.readString(directory.resolve("renders/top.png"), StandardCharsets.UTF_8));
    assertEquals(List.of("p-0123456789abcdef"), names(site.resolve(".ae/plans")));
  }

  @Test
  void aDirectoryOfTheSameIdWithOtherBytesIsAnEngineFault() throws IOException {
    publish(plan());
    Path file = site.resolve(".ae/plans/p-0123456789abcdef/registry.json");
    Files.writeString(file, "{\"registry\":2}", StandardCharsets.UTF_8);

    var fault = assertThrows(EngineFault.class, () -> publish(plan()));

    assertEquals("published-plan-is-its-id", fault.invariant());
    assertTrue(fault.getMessage().contains("registry.json"));
  }

  @Test
  void aPlanOfAnotherSnapshotOrEngineBuildIsTheSamePlanAndTheStoredInfoStays() throws IOException {
    publish(plan());
    Path manifest = site.resolve(".ae/plans/p-0123456789abcdef/manifest.json");
    String again =
        MANIFEST
            .replace(FIRST.text(), LATER.text())
            .replace(BUILD.text(), Fingerprint.of(bytes("next build")).text());
    Planned published = publish(plan(again, LATER));

    // `info` is outside the plan id, and a published plan is immutable.
    assertEquals(".ae/plans/p-0123456789abcdef", published.path());
    assertEquals(Optional.of(new Planned.Publication(LATER, FIRST)), published.publication());
    assertArrayEquals(bytes(MANIFEST), Files.readAllBytes(manifest));
  }

  @Test
  @Timeout(15)
  void simultaneousPublishersOfTheSameIdBothAcceptTheVerifiedWinner() throws Exception {
    PlanFiles.Built later = plan(MANIFEST.replace(FIRST.text(), LATER.text()), LATER);
    String path = ".ae/plans/p-0123456789abcdef";

    List<Planned> published = overlappingPublications(later, PROTECTIONS);
    assertEquals(List.of(path, path), published.stream().map(Planned::path).toList());
    assertEquals(
        List.of(new Planned.Publication(FIRST, FIRST), new Planned.Publication(LATER, FIRST)),
        published.stream().map(result -> result.publication().orElseThrow()).toList());
    assertArrayEquals(bytes(MANIFEST), Files.readAllBytes(site.resolve(path + "/manifest.json")));
  }

  @Test
  @Timeout(15)
  void simultaneousPublishersOfDifferentIdsKeepBothPlansAndTheLastProtections() throws Exception {
    String id = "p-fedcba9876543210";
    PlanFiles.Built otherFiles = plan(MANIFEST.replace(plan().planId(), id), FIRST);
    var other = new PlanFiles.Built(id, otherFiles.files(), List.of(), Set.of(), FIRST);
    byte[] laterProtections = bytes("{\"protections\":[],\"site\":\"other\"}");

    assertEquals(
        List.of(".ae/plans/p-0123456789abcdef", ".ae/plans/" + id),
        overlappingPublications(other, laterProtections).stream().map(Planned::path).toList());
    assertArrayEquals(laterProtections, Files.readAllBytes(site.resolve(ProtectionsFile.PATH)));
    assertEquals(List.of("p-0123456789abcdef", id), names(site.resolve(".ae/plans")));
  }

  private List<Planned> overlappingPublications(PlanFiles.Built later, byte[] protections)
      throws Exception {
    var writing = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var first = new FutureTask<>(() -> publish(pausedPlan(writing, release)));
    Thread firstThread = Thread.ofVirtual().start(first);
    var second = new FutureTask<>(() -> new PlanPublisher(site).publish(later, protections));
    try {
      assertTrue(writing.await(10, TimeUnit.SECONDS), "first publisher reached its plan write");
      Thread secondThread = Thread.ofVirtual().start(second);
      while (!second.isDone() && !waitingForPublication(secondThread)) {
        Thread.sleep(1);
      }
      assertFalse(second.isDone(), "the contender waits while the first publisher is staging");
    } finally {
      release.countDown();
      firstThread.join();
    }

    return List.of(first.get(), second.get());
  }

  private static boolean waitingForPublication(Thread thread) {
    return thread.getState() == Thread.State.WAITING
        && Stream.of(thread.getStackTrace())
            .anyMatch(
                frame -> frame.getClassName().equals("org.assemblyengine.engine.store.StoreLocks"));
  }

  private static PlanFiles.Built pausedPlan(CountDownLatch writing, CountDownLatch release) {
    var files =
        new LinkedHashMap<String, byte[]>(plan().files()) {
          @Override
          public Set<Map.Entry<String, byte[]>> entrySet() {
            writing.countDown();
            try {
              assertTrue(release.await(10, TimeUnit.SECONDS), "release the first publisher");
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new AssertionError(e);
            }
            return super.entrySet();
          }
        };
    return new PlanFiles.Built(plan().planId(), files, List.of(), Set.of(), FIRST);
  }

  @Test
  void aManifestThatDiffersOutsideInfoIsAnEngineFault() throws IOException {
    publish(plan());
    String blocking = MANIFEST.replace("\"blocking\":false", "\"blocking\":true");

    var fault = assertThrows(EngineFault.class, () -> publish(plan(blocking, FIRST)));

    assertEquals("published-plan-is-its-id", fault.invariant());
    assertTrue(fault.getMessage().contains("manifest.json"));
  }

  @Test
  void aStoredManifestThatIsNotTheCanonicalJsonOfAnObjectIsAnEngineFault() throws IOException {
    publish(plan());
    Path manifest = site.resolve(".ae/plans/p-0123456789abcdef/manifest.json");

    for (String stored : List.of("[]", MANIFEST + "\n", "")) {
      Files.writeString(manifest, stored, StandardCharsets.UTF_8);

      var fault = assertThrows(EngineFault.class, () -> publish(plan()));

      assertTrue(fault.getMessage().contains("manifest.json"), stored);
    }
  }

  @Test
  void aManifestWithInvalidInfoCannotBeReusedOrReplaceProtections() throws IOException {
    Path directory = site.resolve(publish(plan()).path());
    Path manifest = directory.resolve("manifest.json");
    Path protections = site.resolve(ProtectionsFile.PATH);
    byte[] proposed = bytes("{\"protections\":[],\"site\":\"other\"}");

    for (String damaged :
        List.of(
            MANIFEST.replace(",\"snapshot\":\"" + FIRST + "\"", ""),
            MANIFEST.replace("\"" + FIRST + "\"", "null"),
            MANIFEST.replace(FIRST.text(), FIRST.text().substring(0, 10)),
            MANIFEST.replace(BUILD.text(), "invalid"),
            MANIFEST.replace("\"snapshot\":", "\"extra\":true,\"snapshot\":"))) {
      Files.writeString(manifest, damaged);

      var fault =
          assertThrows(EngineFault.class, () -> new PlanPublisher(site).publish(plan(), proposed));

      assertEquals("published-plan-is-its-id", fault.invariant());
      assertTrue(fault.getMessage().contains("manifest.json"), damaged);
      assertArrayEquals(PROTECTIONS, Files.readAllBytes(protections));
      assertEquals(damaged, Files.readString(manifest));
    }
  }

  @Test
  void aDirectoryOfThePlanThatCannotBeReadIsAnIoFailureAtThePlan() throws IOException {
    publish(plan());
    Path cells = site.resolve(".ae/plans/p-0123456789abcdef/cells");
    assumeTrue(Files.getFileAttributeView(cells, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(cells);

    Files.setPosixFilePermissions(cells, Set.of());

    try {
      // A user that can read it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(cells));
      var failure = assertThrows(EngineIoException.class, () -> publish(plan()));

      assertEquals(".ae/plans/p-0123456789abcdef", failure.path());
      assertTrue(failure.getMessage().startsWith("publishing the plan failed: "));
    } finally {
      Files.setPosixFilePermissions(cells, originalPermissions);
    }
  }

  @Test
  void aDirectoryOfTheSameIdWithAMissingOrAnExtraFileIsAnEngineFault() throws IOException {
    publish(plan());
    Path directory = site.resolve(".ae/plans/p-0123456789abcdef");

    Files.writeString(directory.resolve("extra.json"), "{}", StandardCharsets.UTF_8);

    assertThrows(EngineFault.class, () -> publish(plan()));

    Files.delete(directory.resolve("extra.json"));
    Files.delete(directory.resolve("cells/c.0.0.json"));

    assertThrows(EngineFault.class, () -> publish(plan()));
  }

  @Test
  void aFailedWriteLeavesNoTemporaryDirectoryAndNoPlan() throws IOException {
    // A file where the plan's `cells` directory has to go.
    var files = new LinkedHashMap<String, byte[]>();
    files.put("cells", bytes("a file"));
    files.put("cells/c.0.0.json", bytes("cells"));
    var broken = new PlanFiles.Built("p-0123456789abcdef", files, List.of(), Set.of(), FIRST);

    var failure = assertThrows(EngineIoException.class, () -> publish(broken));

    assertEquals(".ae/plans/p-0123456789abcdef", failure.path());
    assertTrue(failure.getMessage().startsWith("publishing the plan failed: "));
    assertEquals(List.of(), names(site.resolve(".ae/plans")));
  }

  @Test
  void aPlansDirectoryThatIsAFileIsAnIoFailureAtThePlansPath() throws IOException {
    Files.createDirectories(site.resolve(".ae"));
    Files.writeString(site.resolve(".ae/plans"), "not a directory", StandardCharsets.UTF_8);

    var failure = assertThrows(EngineIoException.class, () -> publish(plan()));

    assertEquals(".ae/plans/p-0123456789abcdef", failure.path());
    assertFalse(Files.isDirectory(site.resolve(".ae/plans")));
  }
}
