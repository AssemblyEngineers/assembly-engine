package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.engine.plan.directory.DirectoryTree;

/// Runs real filesystem operations and models one power-loss outcome, in which only forced updates
/// survive. Each directory force records its immediate entries. File bytes and directory entries
/// follow their inode when renamed, so forcing a parent never flushes the contents of a child.
public final class ForcedFileSystem implements FileDurability {
  /// Stable across rename, with the creation time distinguishing reused filesystem keys.
  private record Inode(Object key, FileTime created) {}

  /// The inode and kind of a name in a forced directory. A symlink's target is part of its entry.
  private record Entry(Inode inode, boolean directory, Optional<Path> link) {}

  /// An abrupt stop before a force can persist anything at the chosen boundary.
  public static final class PowerCut extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private PowerCut(Path path) {
      super("power cut before forcing " + path);
    }
  }

  private final Map<Inode, Map<String, Entry>> directories = new LinkedHashMap<>();
  private final Map<Inode, byte[]> bytes = new LinkedHashMap<>();
  private final Entry root;
  private Predicate<Path> cut = _ -> false;

  /// Treats the initial contents of the site as durable.
  public ForcedFileSystem(Path site) throws IOException {
    root = entry(site);
    for (Path path : DirectoryTree.paths(site)) {
      record(path);
    }
  }

  /// Stops at the first matching force without giving the transaction an opportunity to recover.
  public void cutBefore(Predicate<Path> boundary) {
    cut = boundary;
  }

  @Override
  public void force(Path path, FileChannel channel) throws IOException {
    if (cut.test(path)) {
      throw new PowerCut(path);
    }
    FileDurability.SYSTEM.force(path, channel);
    record(path);
  }

  /// Reconstructs a fresh site from the durable image alone.
  public Path recoverInto(Path site) throws IOException {
    restore(root, site);
    return site;
  }

  private void record(Path path) throws IOException {
    Entry entry = entry(path);
    if (entry.directory()) {
      directories.put(entry.inode(), children(path));
    } else if (entry.link().isEmpty()) {
      bytes.put(entry.inode(), Files.readAllBytes(path));
    }
  }

  private static Map<String, Entry> children(Path directory) throws IOException {
    var entries = new LinkedHashMap<String, Entry>();
    try (var paths = Files.list(directory)) {
      for (Path child : paths.sorted().toList()) {
        entries.put(child.getFileName().toString(), entry(child));
      }
    }
    return entries;
  }

  private static Entry entry(Path path) throws IOException {
    var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    var inode = new Inode(Objects.requireNonNull(attrs.fileKey()), attrs.creationTime());
    Optional<Path> link =
        attrs.isSymbolicLink() ? Optional.of(Files.readSymbolicLink(path)) : Optional.empty();
    return new Entry(inode, attrs.isDirectory(), link);
  }

  private void restore(Entry entry, Path path) throws IOException {
    if (entry.directory()) {
      Files.createDirectory(path);
      for (var child : directories.getOrDefault(entry.inode(), Map.of()).entrySet()) {
        restore(child.getValue(), path.resolve(child.getKey()));
      }
    } else if (entry.link().isPresent()) {
      Files.createSymbolicLink(path, entry.link().orElseThrow());
    } else {
      Files.write(path, bytes.getOrDefault(entry.inode(), new byte[0]));
    }
  }
}
