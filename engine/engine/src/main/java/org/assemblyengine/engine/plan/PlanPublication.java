package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Comparator;
import java.util.Map;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.store.StoreLocks;

/// The recoverable part of publishing a new plan. The publisher holds the exclusive publication
/// lock. A reader holds its shared side, so it can use the previous protections if the publisher
/// stopped or rollback failed.
///
/// The pending marker is made durable after both staged artifacts and the rollback state. While it
/// exists, two atomic renames consume their sources in order: the next protections, then the staged
/// plan directory. The protections rename is forced before the plan rename. After a power loss, a
/// surviving staged plan means the plan rename did not persist and the old protections must be
/// restored if the protections rename persisted. The marker's deletion is forced before any
/// remaining staging paths are removed, since their presence distinguishes these states. Each
/// rename stays within one parent and must survive a crash as a single directory update.
public final class PlanPublication {
  static final String STAGED_PLAN = PlanPaths.PLANS + "/.publish";
  static final String NEXT = ".ae/.protections-next";
  static final String PREVIOUS = ".ae/.protections-previous";
  static final String PREVIOUS_ABSENT = ".ae/.protections-absent";
  static final String PENDING = ".ae/.publish-pending";

  private final Path site;
  private final Path metadata;
  private final Path plans;
  private final Path staged;
  private final Path protections;
  private final String protectionsPath;
  private final Path next;
  private final Path previous;
  private final Path previousAbsent;
  private final Path pending;
  private final FileDurability durability;

  /// Resolves the transaction paths of one site. Each source stays on its target's filesystem.
  PlanPublication(Path site) {
    this(site, FileDurability.SYSTEM);
  }

  /// Uses the given persistence boundary for the staged and published paths.
  PlanPublication(Path site, FileDurability durability) {
    this(site, site.resolve(".ae"), durability);
  }

  /// Publication scratch lives beside its targets, inside the same world store.
  PlanPublication(WorldView layout, FileDurability durability) {
    this(layout.root(), layout.store(), durability);
  }

  /// The same rename sequence and recovery rules apply in either storage namespace.
  private PlanPublication(Path site, Path metadata, FileDurability durability) {
    this.site = site;
    this.metadata = metadata;
    plans = metadata.resolve("plans");
    staged = plans.resolve(".publish");
    protections = metadata.resolve("protections.json");
    protectionsPath = metadata.getFileName() + "/protections.json";
    next = metadata.resolve(".protections-next");
    previous = metadata.resolve(".protections-previous");
    previousAbsent = metadata.resolve(".protections-absent");
    pending = metadata.resolve(".publish-pending");
    this.durability = durability;
  }

  Path stagedPlan() {
    return staged;
  }

  /// A verified directory only needs new evidence.
  enum SharedPublication {
    INSTALL,
    RENEW
  }

  /// Force the sibling first. A crash can leave an orphan proof but cannot expose a new plan
  /// without its proof. A fresh comparison replaces any orphan before installing the directory.
  void publishShared(PlanFiles.Built plan, Path coverage, byte[] proof, SharedPublication operation)
      throws IOException {
    Path nextCoverage = plans.resolve(".publish-coverage");
    WorldView.checkManagedParent(site, coverage);
    WorldView.checkManagedParent(site, nextCoverage);
    WorldView.checkManagedParent(site, staged);
    if (!Files.notExists(coverage, LinkOption.NOFOLLOW_LINKS)
        && !Files.isRegularFile(coverage, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Expected a regular coverage file at " + coverage);
    }
    Files.createDirectories(plans);
    if (Files.isRegularFile(nextCoverage, LinkOption.NOFOLLOW_LINKS)) Files.delete(nextCoverage);
    clearStagedPlan();
    if (operation == SharedPublication.INSTALL) {
      stagePlan(plan);
      durability.force(metadata);
    }
    durability.write(nextCoverage, proof, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    replace(nextCoverage, coverage);
    durability.force(plans);
    if (operation == SharedPublication.INSTALL) {
      Path target = plans.resolve(plan.planId());
      Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
      durability.force(plans);
    }
  }

  /// Forces the staged tree through `plans/`. The marker must wait until `.ae/` is durable too.
  void stagePlan(PlanFiles.Built plan) throws IOException {
    Files.createDirectory(staged);
    for (Map.Entry<String, byte[]> file : plan.files().entrySet()) {
      Path target = staged.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      durability.write(
          target, file.getValue(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }
    for (Path path : DirectoryTree.paths(staged).reversed()) {
      if (Files.isDirectory(path)) {
        durability.force(path);
      }
    }
    durability.force(plans);
  }

  /// Stages the new protections with the mode the site's umask gives a new file.
  void stageProtections(byte[] bytes) throws EngineIoException {
    try {
      durability.write(next, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new EngineIoException(protectionsPath, "writing the protections", e);
    }
  }

  /// Records rollback state before the first move of a new plan. A republish has only one move.
  void markPending() throws EngineIoException {
    try {
      savePreviousProtections();
      // This also anchors the publication lock, so a reader after restart uses the marker.
      durability.force(metadata);
      durability.force(site);
      Files.createFile(pending);
      durability.force(metadata);
    } catch (IOException e) {
      throw new EngineIoException(protectionsPath, "preparing protections rollback", e);
    }
  }

  /// Preserves the old file or records its absence before a reader can need the backup.
  private void savePreviousProtections() throws IOException {
    try {
      // Keep the backup beside the live file so a relative symbolic link still resolves there.
      Files.copy(
          protections, previous, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
    } catch (NoSuchFileException _) {
      Files.createFile(previousAbsent);
      return;
    }
    if (!Files.isSymbolicLink(previous)) {
      durability.force(previous);
    }
  }

  /// Moves the complete new protections into place before the plan can be installed.
  void replaceProtections() throws EngineIoException {
    try {
      replace(next, protections);
      durability.force(metadata);
    } catch (IOException e) {
      throw new EngineIoException(protectionsPath, "writing the protections", e);
    }
  }

  private static void replace(Path source, Path target) throws IOException {
    // Atomic replacement of an existing name is a requirement of the site's filesystem provider.
    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
  }

  private boolean needsRollback() throws IOException {
    return present(pending) && !present(next) && present(staged);
  }

  /// Resolves the committed protections even if an interrupted transaction still needs rollback.
  Path visibleProtections() throws IOException {
    if (needsRollback() && (present(previous) || present(previousAbsent))) {
      return previous;
    }
    return protections;
  }

  /// Resolves an interrupted publication, leaving its rollback state intact if restoration fails.
  void recover() throws IOException {
    if (present(pending)) {
      if (!present(staged)) {
        durability.force(plans);
      } else if (!present(next)) {
        restorePreviousProtections();
        // A prior recovery may have consumed the backup without forcing the restoration.
        durability.force(metadata);
      }
    }
    clear();
  }

  /// Recovers only a recorded world publication. The caller holds the world operation lock.
  public static void recover(WorldView layout) throws IOException {
    if (!present(layout.root().resolve(PlanPaths.pending(layout)))) return;
    try (var _ = StoreLocks.publish(layout)) {
      new PlanPublication(layout, FileDurability.SYSTEM).recover();
    }
  }

  /// A consumed backup means a previous recovery already restored it by atomic rename. Restoring
  /// absence can be repeated while the absence marker is still there.
  private void restorePreviousProtections() throws IOException {
    if (present(previous)) {
      replace(previous, protections);
    } else if (present(previousAbsent)) {
      Files.deleteIfExists(protections);
    }
  }

  /// Retires the marker before removing scratch paths whose presence carries transaction state.
  void clear() throws IOException {
    Files.deleteIfExists(pending);
    durability.force(metadata);
    Files.deleteIfExists(next);
    Files.deleteIfExists(previous);
    Files.deleteIfExists(previousAbsent);
    clearStagedPlan();
  }

  /// Remove an abandoned private tree only after its transaction has been resolved.
  private void clearStagedPlan() throws IOException {
    if (present(staged)) {
      for (Path path :
          DirectoryTree.paths(staged).stream().sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  /// Distinguishes absence from an inaccessible path, which could otherwise expose tentative bytes.
  private static boolean present(Path path) throws IOException {
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
      return false;
    }
    Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    return true;
  }
}
