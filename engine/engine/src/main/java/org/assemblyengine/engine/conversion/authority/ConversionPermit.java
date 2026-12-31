package org.assemblyengine.engine.conversion.authority;

import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.assemblyengine.canonical.json.Fingerprint;

/// A short-lived authority to open the checked private projection during a conversion.
public final class ConversionPermit {
  private final Path sibling;
  private final FileLock lock;
  private final Fingerprint journal;

  /// Bind this permit to the exact journal revision under the exclusive operation lock.
  public ConversionPermit(Path sibling, FileLock lock, Fingerprint journal) {
    this.sibling = sibling;
    this.lock = lock;
    this.journal = journal;
  }

  /// A stale permit, a substituted journal or a missing private fence must never open a world.
  public Path checkedStage() throws IOException {
    Path stage = sibling.resolve("stage");
    Path marker = stage.resolve(".ae-conversion");
    Path record = sibling.resolve("journal.json");
    if (!lock.isValid()
        || lock.isShared()
        || !Files.isDirectory(sibling, LinkOption.NOFOLLOW_LINKS)
        || !Files.isDirectory(stage, LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
        || !Files.readString(marker, java.nio.charset.StandardCharsets.UTF_8)
            .equals(sibling.getFileName().toString())
        || !Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)
        || !Fingerprint.of(Files.readAllBytes(record)).equals(journal)) {
      throw new IOException("Invalid conversion authority.");
    }
    return stage;
  }
}
