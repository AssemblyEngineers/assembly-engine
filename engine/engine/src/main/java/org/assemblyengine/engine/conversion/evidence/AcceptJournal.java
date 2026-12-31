package org.assemblyengine.engine.conversion.evidence;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.layout.WorldView;

/// An accept journal contains original paths and must stay outside the archive.
public final class AcceptJournal {
  public static final String PENDING = ".ae/solver-store-accept.pending";

  private AcceptJournal() {}

  /// A preview must recognize even a dangling link without opening or interpreting the journal.
  public static void checkPending(Path root) throws WorldView.Invalid {
    Path store = root.resolve(".ae");
    if (Files.notExists(store, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)) {
      throw new WorldView.Invalid(".ae", "Unsafe original store.");
    }
    if (Files.notExists(root.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) return;
    String reason =
        Files.notExists(root.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)
            ? "Open the site in the client that started the accept, let it finish or put back the accept, then convert again."
            : "This journal uses original site paths. Leave it in place and resolve it before accepting.";
    throw new WorldView.Invalid(PENDING, PENDING + ". " + reason);
  }

  /// An older interrupted operation must never publish legacy journal paths during recovery.
  public static void checkInventory(List<ArchiveEntry> entries) throws WorldView.Invalid {
    for (var entry : entries) {
      if (entry.path().equals(PENDING) || entry.path().startsWith(PENDING + "/")) {
        throw new WorldView.Invalid(PENDING, PENDING + ". This journal uses original site paths.");
      }
    }
  }
}
