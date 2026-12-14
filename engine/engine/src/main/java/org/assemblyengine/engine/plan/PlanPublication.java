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
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.plan.directory.PlanPaths;

/// The recoverable part of publishing a new plan. The publisher holds the exclusive publication
/// lock. A reader holds its shared side, so it can use the previous protections if the publisher
/// stopped or rollback failed.
///
/// The pending marker is created after staging both artifacts and saving the old protections. While
/// it exists, the two moves consume their sources in order: the next protections, then the staged
/// plan directory. Installing the plan commits the pair. Recovery restores the old protections when
/// only the first move happened. It removes the marker before removing any remaining staging paths,
/// so interruption during cleanup cannot be mistaken for a commit.
final class PlanPublication {
  static final String STAGED_PLAN = PlanPaths.PLANS + "/.publish";
  static final String NEXT = ".ae/.protections-next";
  static final String PREVIOUS = ".ae/.protections-previous";
  static final String PREVIOUS_ABSENT = ".ae/.protections-absent";
  static final String PENDING = ".ae/.publish-pending";

  private final Path staged;
  private final Path protections;
  private final Path next;
  private final Path previous;
  private final Path previousAbsent;
  private final Path pending;

  /// Resolves the transaction paths of one site. Each source stays on its target's filesystem.
  PlanPublication(Path site) {
    staged = site.resolve(STAGED_PLAN);
    protections = site.resolve(ProtectionsFile.PATH);
    next = site.resolve(NEXT);
    previous = site.resolve(PREVIOUS);
    previousAbsent = site.resolve(PREVIOUS_ABSENT);
    pending = site.resolve(PENDING);
  }

  Path stagedPlan() {
    return staged;
  }

  /// Stages the new protections with the mode the site's umask gives a new file.
  void stageProtections(byte[] bytes) throws EngineIoException {
    try {
      Files.write(next, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new EngineIoException(ProtectionsFile.PATH, "writing the protections", e);
    }
  }

  /// Records rollback state before the first move of a new plan. A republish has only one move.
  void markPending() throws EngineIoException {
    try {
      savePreviousProtections();
      Files.createFile(pending);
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
    }
  }

  /// Moves the complete new protections into place before the plan can be installed.
  void replaceProtections() throws EngineIoException {
    try {
      replace(next, protections);
    } catch (IOException e) {
      throw new EngineIoException(ProtectionsFile.PATH, "writing the protections", e);
    }
  }

  private static void replace(Path source, Path target) throws IOException {
    Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
    if (needsRollback()) {
      if (present(previous)) {
        replace(previous, protections);
      } else if (present(previousAbsent)) {
        Files.deleteIfExists(protections);
      }
      // If the backup has been consumed, a previous recovery already restored it. Deleting a
      // first publication's protections is idempotent while the absence marker is still there.
    }
    clear();
  }

  /// Retires the marker before removing scratch paths whose presence carries transaction state.
  void clear() throws IOException {
    Files.deleteIfExists(pending);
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
