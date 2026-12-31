package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.layout.WorldView;

/// Probe all existing session files before reading their contents. Keep the same descriptors
/// through confirmation, quarantine and cleanup, including when a ledger has no jobs yet.
final class LedgerLocks implements AutoCloseable {
  private final List<LockedInput> held = new ArrayList<>();

  private LedgerLocks() {}

  /// Inspect existing names only. Never create a ledger or a job directory for preview.
  static LedgerLocks acquire(Path root) throws IOException {
    var locks = new LedgerLocks();
    Path jobs = root.resolve(".ae/jobs");
    if (Files.isSymbolicLink(root.resolve(".ae")) || Files.isSymbolicLink(jobs)) {
      throw new IOException("Unsafe job directory.");
    }
    if (!Files.isDirectory(jobs, LinkOption.NOFOLLOW_LINKS)) return locks;
    try (var files = Files.list(jobs)) {
      for (Path file : files.sorted().toList()) {
        if (LockedInput.ledger(file.getFileName().toString())
            && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
          locks.held.add(LockedInput.lockLedger(file));
        }
      }
      return locks;
    } catch (IOException failure) {
      locks.close();
      throw failure;
    }
  }

  /// Refuse a new ledger or replacement between enumeration and inventory capture.
  void check(Path root, List<ArchiveEntry> entries) throws IOException {
    int count = 0;
    for (var entry : entries) {
      if (!LedgerRestore.ledger(entry)) continue;
      Path path = root.resolve(entry.path());
      if (held.stream().noneMatch(lock -> lock.owns(path))) {
        throw new WorldView.Invalid(
            entry.path(), "Close ae serve and any running jobs, then retry.");
      }
      LockedInput.requireIdentity(path);
      count++;
    }
    if (count != held.size()) throw new WorldView.Invalid(".ae/jobs", "Jobs changed. Retry.");
  }

  /// Recovery may find the original ledger on either side of a recorded rename.
  static LedgerLocks recover(Journal journal) throws IOException {
    var locks = new LedgerLocks();
    try {
      for (var move : journal.quarantine) locks.recover(journal, move);
      for (var move : journal.publication) locks.recover(journal, move);
      return locks;
    } catch (IOException failure) {
      locks.close();
      throw failure;
    }
  }

  /// Open just one descriptor when an interrupted restoration has both names.
  private void recover(Journal journal, Journal.Move move) throws IOException {
    if (!LedgerRestore.ledger(move.entry())) return;
    Path source = journal.root.resolveSibling(move.source());
    Path destination = journal.root.resolveSibling(move.destination());
    if (LedgerRestore.pendingPair(journal, move)) {
      held.add(LockedInput.lockLinkedLedger(source, destination));
      return;
    }
    for (Path file : List.of(source, destination)) {
      if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        held.add(LockedInput.lockLedger(file));
      }
    }
  }

  @Override
  public void close() throws IOException {
    IOException failure = null;
    for (var lock : held.reversed()) {
      try {
        lock.close();
      } catch (IOException problem) {
        if (failure == null) failure = problem;
        else failure.addSuppressed(problem);
      }
    }
    if (failure != null) throw failure;
  }
}
