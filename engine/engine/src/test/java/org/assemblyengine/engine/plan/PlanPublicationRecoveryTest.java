package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.StoreLocks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises both rename failures and the on-disk states a stopped publisher leaves for readers and
/// the next writer.
class PlanPublicationRecoveryTest {
  private static final String OLD = "p-0123456789abcdef";
  private static final String NEW = "p-fedcba9876543210";
  private static final String PROTECTED =
      "{\"protections\":[{\"dimension\":\"minecraft:overworld\",\"max\":[1,1,1],\"min\":[0,0,0]}],\"site\":\"hall\"}";
  private static final String EMPTY = "{\"protections\":[],\"site\":\"hall\"}";

  @TempDir Path site;

  @Test
  void failedProtectionsReplacementLeavesThePlanUnpublished() throws IOException {
    Path directory = Files.createDirectories(site.resolve(ProtectionsFile.PATH));
    Path obstruction = Files.writeString(directory.resolve("occupied"), "keep");

    var failure = assertThrows(EngineIoException.class, () -> publish(NEW, EMPTY));

    assertEquals(ProtectionsFile.PATH, failure.path());
    assertEquals("keep", Files.readString(obstruction));
    assertFalse(Files.exists(planPath(NEW)));
    assertClean();
  }

  @Test
  void failedPlanRenameRestoresPreviousProtectionsByteForByte() throws IOException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    publish(OLD, PROTECTED);
    Path target = Files.createSymbolicLink(planPath(NEW), Path.of("missing"));

    var failure = assertThrows(EngineIoException.class, () -> publish(NEW, EMPTY));

    assertEquals(PlanPaths.directory(NEW), failure.path());
    assertEquals(Path.of("missing"), Files.readSymbolicLink(target));
    assertArrayEquals(bytes(PROTECTED), Files.readAllBytes(site.resolve(ProtectionsFile.PATH)));
    assertTrue(Files.isRegularFile(planPath(OLD).resolve(PlanFiles.MANIFEST)));
    assertClean();
  }

  @Test
  void failedFirstPlanRenameRestoresTheAbsenceOfProtections() throws IOException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Files.createDirectories(planPath(NEW).getParent());
    Files.createSymbolicLink(planPath(NEW), Path.of("missing"));

    var failure = assertThrows(EngineIoException.class, () -> publish(NEW, EMPTY));

    assertEquals(PlanPaths.directory(NEW), failure.path());
    assertFalse(Files.exists(site.resolve(ProtectionsFile.PATH)));
    assertClean();
  }

  @Test
  void readersUseTheOldProtectionsWhenRollbackIsBlockedAndTheNextPublisherRetriesIt()
      throws IOException {
    publish(OLD, PROTECTED);
    Path live = site.resolve(ProtectionsFile.PATH);
    try (StoreLocks.Publication _ = StoreLocks.publish(site)) {
      stagedReplacement().replaceProtections();
    }
    assertArrayEquals(bytes(EMPTY), Files.readAllBytes(live));
    assertVisibleBoxes(1);
    assertArrayEquals(bytes(EMPTY), Files.readAllBytes(live), "reading never repairs the file");

    Files.delete(live);
    Path obstruction = Files.writeString(Files.createDirectory(live).resolve("occupied"), "keep");
    assertThrows(EngineIoException.class, () -> publish(NEW, EMPTY));
    assertEquals("keep", Files.readString(obstruction));
    assertVisibleBoxes(1);

    Files.delete(obstruction);
    Files.delete(live);
    refuseAnotherPublication();
    assertArrayEquals(bytes(PROTECTED), Files.readAllBytes(live));
    assertFalse(Files.exists(planPath(NEW)));
    assertClean();
  }

  @Test
  void interruptedFirstPublicationIsMissingForReadersAndIsRolledBack() throws IOException {
    try (StoreLocks.Publication _ = StoreLocks.publish(site)) {
      stagedReplacement().replaceProtections();
    }
    var refused = assertInstanceOf(Reading.Refused.class, ProtectionsFile.read(site));
    assertEquals(Cause.MISSING, refused.refusal().cause());

    refuseAnotherPublication();
    assertFalse(Files.exists(site.resolve(ProtectionsFile.PATH)));
    assertFalse(Files.exists(planPath(NEW)));
    assertClean();
  }

  @Test
  void interruptedRollbackKeepsTheProtectionsItAlreadyRestored() throws IOException {
    publish(OLD, PROTECTED);
    Path live = site.resolve(ProtectionsFile.PATH);
    try (StoreLocks.Publication _ = StoreLocks.publish(site)) {
      stagedReplacement().replaceProtections();
      Files.move(
          site.resolve(PlanPublication.PREVIOUS),
          live,
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING);
    }
    assertVisibleBoxes(1);
    refuseAnotherPublication();
    assertArrayEquals(bytes(PROTECTED), Files.readAllBytes(live));
    assertClean();
  }

  @Test
  void anInstalledPlanCommitsItsProtectionsEvenIfCleanupWasInterrupted() throws IOException {
    publish(OLD, PROTECTED);
    try (StoreLocks.Publication _ = StoreLocks.publish(site)) {
      PlanPublication publication = stagedReplacement();
      publication.replaceProtections();
      Files.move(publication.stagedPlan(), planPath(NEW), StandardCopyOption.ATOMIC_MOVE);
    }
    assertVisibleBoxes(0);
    refuseAnotherPublication();
    assertArrayEquals(bytes(EMPTY), Files.readAllBytes(site.resolve(ProtectionsFile.PATH)));
    assertEquals(manifest(NEW), Files.readString(planPath(NEW).resolve(PlanFiles.MANIFEST)));
    assertClean();
  }

  // Stopping after a real transaction operation leaves the same paths as a process exiting there.
  private PlanPublication stagedReplacement() throws IOException {
    var publication = new PlanPublication(site);
    Files.createDirectories(publication.stagedPlan());
    Files.writeString(publication.stagedPlan().resolve(PlanFiles.MANIFEST), manifest(NEW));
    publication.stageProtections(bytes(EMPTY));
    publication.markPending();
    return publication;
  }

  // A failure after recovery lets the test see its effect without a new successful commit.
  private void refuseAnotherPublication() throws IOException {
    String obstructed = "p-0000000000000000";
    Files.writeString(planPath(obstructed), "occupied");
    assertThrows(EngineFault.class, () -> publish(obstructed, EMPTY));
  }

  private void assertVisibleBoxes(int count) throws EngineIoException {
    var visible = assertInstanceOf(Reading.Accepted.class, ProtectionsFile.read(site));
    var protections = assertInstanceOf(ProtectionsFile.Content.class, visible.value());
    assertEquals(count, protections.boxes().size());
  }

  private void assertClean() {
    for (String scratch :
        List.of(
            PlanPublication.PENDING,
            PlanPublication.NEXT,
            PlanPublication.PREVIOUS,
            PlanPublication.PREVIOUS_ABSENT,
            PlanPublication.STAGED_PLAN)) {
      assertFalse(Files.exists(site.resolve(scratch)), scratch);
    }
  }

  private void publish(String id, String protections) throws EngineIoException {
    var files = new LinkedHashMap<String, byte[]>();
    files.put(PlanFiles.MANIFEST, bytes(manifest(id)));
    var plan = new PlanFiles.Built(id, files, List.of(), Set.of());
    new PlanPublisher(site).publish(plan, bytes(protections));
  }

  private Path planPath(String id) {
    return site.resolve(PlanPaths.directory(id));
  }

  private static String manifest(String id) {
    return "{\"blocking\":false,\"info\":{},\"plan_id\":\"" + id + "\"}";
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
