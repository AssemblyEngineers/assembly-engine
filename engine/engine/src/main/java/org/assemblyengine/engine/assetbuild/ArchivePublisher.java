package org.assemblyengine.engine.assetbuild;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.AssetsBuilt;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;

/// Writes the archive to its place in one step. The bytes go to a scratch file in the folder of the
/// archive and the scratch file is moved onto the archive's path, so the path holds the whole
/// archive or what it held before. The scratch file is gone when the write ends any way.
final class ArchivePublisher {
  private static final String SCRATCH = ".ae-assets-";

  private ArchivePublisher() {}

  /// Writes the entries as a zip file at `out`, relative to the site, replacing a file already
  /// there, and returns what was written.
  static AssetsBuilt publish(Path site, String out, List<ZipLayout.Item> items)
      throws EngineIoException {
    Path target = site.resolve(out);
    Path folder = Objects.requireNonNullElse(target.getParent(), site);

    try {
      Path scratch = SiteDirectory.createScratchFile(folder, SCRATCH);
      // An interrupt ends the process without running the cleanup below, so the file is removed
      // then. It is released once moved or removed, because its name is free for another run.
      Object token = ScratchGuard.guard(scratch);
      try {
        write(scratch, items);
        Fingerprint fingerprint = fingerprint(scratch);
        Files.move(scratch, target, StandardCopyOption.ATOMIC_MOVE);
        return new AssetsBuilt(items.size(), out, fingerprint.text());
      } catch (IOException e) {
        remove(scratch, e);
        throw e;
      } finally {
        ScratchGuard.release(scratch, token);
      }
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(out, "writing the file", e);
    }
  }

  /// Writes the zip file and forces it to the disk, so that after a power loss the moved file is
  /// not a short one.
  private static void write(Path scratch, List<ZipLayout.Item> items) throws IOException {
    try (FileChannel channel = FileChannel.open(scratch, StandardOpenOption.WRITE)) {
      OutputStream file = new BufferedOutputStream(Channels.newOutputStream(channel));
      ZipLayout.write(items, file);
      file.flush();
      channel.force(true);
    }
  }

  private static Fingerprint fingerprint(Path scratch) throws IOException {
    try (InputStream bytes = Files.newInputStream(scratch)) {
      return Fingerprint.of(bytes);
    }
  }

  /// Removes the scratch file after a failed write, and keeps the failure that made it end if the
  /// scratch file cannot be removed too.
  private static void remove(Path scratch, IOException failure) {
    try {
      Files.deleteIfExists(scratch);
    } catch (IOException e) {
      failure.addSuppressed(e);
    }
  }
}
