package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.layout.WorldView;

/// A ledger may be restored only by publishing a name that cannot replace a new session.
final class LedgerRestore {
  private LedgerRestore() {}

  /// Only regular session files can use the two-name restoration protocol.
  static boolean ledger(ArchiveEntry entry) {
    return entry.fingerprint().isPresent() && entry.path().matches("[.]ae/jobs/serve-[1-9][0-9]*");
  }

  /// Probe the same filesystem as the sibling before taking the index lock or writing a journal.
  static void checkSupport(Path root, List<ArchiveEntry> entries) throws IOException {
    if (entries.stream().noneMatch(LedgerRestore::ledger)) return;
    checkSupport(root, java.util.Objects.requireNonNull(root.getParent()));
  }

  /// A mount at the site root can separate the published ledger from the sibling's slots.
  static void checkSupport(Path root, Path stagingParent) throws IOException {
    try {
      if (!Files.getFileStore(root).equals(Files.getFileStore(stagingParent))) {
        throw new WorldView.Invalid(
            ".ae/jobs", "Move the site and staging directory to the same filesystem, then retry.");
      }
      Path source = Files.createTempFile(stagingParent, ".ae-ledger-", ".tmp");
      try {
        Path link = source.resolveSibling(source.getFileName() + ".link");
        Files.createLink(link, source);
        try {
          if (!pair(source, link)) throw new IOException("Unverifiable hard link.");
        } finally {
          Files.delete(link);
        }
      } finally {
        Files.delete(source);
      }
    } catch (WorldView.Invalid blocked) {
      throw blocked;
    } catch (IOException | UnsupportedOperationException failure) {
      throw new WorldView.Invalid(
          ".ae/jobs", "Use a writable filesystem with verifiable hard links, then retry.");
    }
  }

  /// Only the current reverse quarantine or forward undo intent can have two names.
  static boolean pendingPair(Journal journal, Journal.Move move) throws IOException {
    if (!journal.intent || !journal.current().equals(move) || !ledger(move.entry())) return false;
    Path source = journal.root.resolveSibling(move.source());
    Path destination = journal.root.resolveSibling(move.destination());
    if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)
        || !Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) return false;
    if (!pair(source, destination)) throw conflict(move.entry());
    return true;
  }

  /// A third link or an unverifiable inode cannot authorize deletion of either name.
  private static boolean pair(Path source, Path destination) throws IOException {
    return Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
        && Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)
        && LockedInput.identity(source).equals(LockedInput.identity(destination))
        && Files.isSameFile(source, destination)
        && Files.getAttribute(source, "unix:nlink", LinkOption.NOFOLLOW_LINKS).equals(2);
  }

  /// Read the linked bytes through the held descriptor, never through a second open.
  static void checkPair(Path source, Path destination, ArchiveEntry expected) throws IOException {
    if (!pair(source, destination) || Files.size(source) != expected.size())
      throw conflict(expected);
    try (var input = LockedInput.open(destination)) {
      if (!Fingerprint.of(input).equals(expected.fingerprint().orElseThrow()))
        throw conflict(expected);
    }
  }

  /// The caller has checked the private file and both parents under the recorded move intent.
  static void link(Path source, Path destination, ArchiveEntry expected) throws IOException {
    try {
      Files.createLink(destination, source);
    } catch (FileAlreadyExistsException occupied) {
      throw conflict(expected);
    }
  }

  /// Keep both the archived bytes and any registration that won the original name.
  static WorldView.Invalid conflict(ArchiveEntry expected) {
    return new WorldView.Invalid(
        expected.path(),
        "Close ae serve, preserve the conflicting files for "
            + expected.path()
            + " and retry recovery.");
  }
}
