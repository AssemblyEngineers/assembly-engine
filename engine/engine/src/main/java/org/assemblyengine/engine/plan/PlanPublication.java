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
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.store.FileDurability;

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
final class PlanPublication {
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
    this.site = site;
    metadata = site.resolve(".ae");
    plans = site.resolve(PlanPaths.PLANS);
    staged = site.resolve(STAGED_PLAN);
    protections = site.resolve(ProtectionsFile.PATH);
    next = site.resolve(NEXT);
    previous = site.resolve(PREVIOUS);
    previousAbsent = site.resolve(PREVIOUS_ABSENT);
    pending = site.resolve(PENDING);
    this.durability = durability;
  }

  Path stagedPlan() {
    return staged;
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
      throw new EngineIoException(ProtectionsFile.PATH, "writing the protections", e);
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
      throw new EngineIoException(ProtectionsFile.PATH, "preparing protections rollback", e);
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
      throw new EngineIoException(ProtectionsFile.PATH, "writing the protections", e);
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
