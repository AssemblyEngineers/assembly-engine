package org.assemblyengine.engine.render.scene;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;

/// The files of scene requests in a site's `.ae/scene/`: scene tiles in `tiles/` and design cells
/// files in `cells/`, each named by a digest.
///
/// A file is written to a scratch file in `.ae/scene/` and moved onto its name with one atomic
/// move, so a reader never sees half a file, and the scratch file is gone when the write ends,
/// however it ends. A file that exists at its name is kept as it is. The store reads, writes and
/// removes nothing through a symbolic link at `.ae/scene`, `tiles` or `cells`, since a link can
/// lead out of the site; a request finds such a link first with [#hasLink()] and is refused.
public final class SceneStore {
  private static final String SCENE = ".ae/scene";
  // The writes of this process, which number their scratch files.
  private static final AtomicLong WRITES = new AtomicLong();
  private static final Pattern SCRATCH =
      Pattern.compile("scratch-([0-9]+)-([0-9]+)-([0-9]+)\\.tmp");

  /// The folders of the store a file lies in.
  public enum Folder {
    /// Scene tiles.
    TILES("tiles"),
    /// Design cells files.
    CELLS("cells");

    private final String name;

    Folder(String name) {
      this.name = name;
    }
  }

  /// Where a file is and whether the request wrote it.
  ///
  /// @param path the file relative to the site directory, with `/` between names
  /// @param built whether the request wrote the file, false when it was at its name already
  public record Placed(String path, boolean built) {}

  private final Path site;
  private final String directory;

  /// The store of a site.
  public SceneStore(Path site) {
    this.site = site;
    this.directory = SCENE;
  }

  /// Scene files belong to the selected world, outside an assembly's input inventory.
  public SceneStore(WorldView world) {
    this.site = world.root();
    this.directory = ".ae-world/scene";
  }

  /// Whether `.ae/scene`, its `tiles` or its `cells` is a symbolic link, to a folder or to anything
  /// else.
  public boolean hasLink() {
    for (String folder : new String[] {directory, directory + "/tiles", directory + "/cells"}) {
      if (Files.isSymbolicLink(site.resolve(folder))) {
        return true;
      }
    }

    return false;
  }

  /// Removes abandoned scratch files without following links or touching published files.
  ///
  /// @throws EngineIoException when the scene directory cannot be listed or a scratch file removed
  public void recover() throws EngineIoException {
    recover(pid -> pid != 0 && ProcessHandle.of(pid).isPresent());
  }

  /// Removes scratch files whose owners are not live according to the supplied process lookup. A
  /// lookup that throws [SecurityException] is treated as live.
  ///
  /// @throws EngineIoException when the scene directory cannot be listed or a scratch file removed
  public void recover(LongPredicate live) throws EngineIoException {
    Path scene = site.resolve(directory);
    try {
      Optional<BasicFileAttributes> before = entryAttributes(scene);
      if (before.isEmpty() || before.orElseThrow().isSymbolicLink()) {
        return;
      }

      try (DirectoryStream<Path> entries = Files.newDirectoryStream(scene)) {
        BasicFileAttributes pathAttributes =
            Files.readAttributes(scene, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (pathAttributes.isSymbolicLink()) {
          return;
        }
        if (entries instanceof SecureDirectoryStream<Path> secure) {
          BasicFileAttributes openedAttributes =
              secure.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
          Object key = openedAttributes.fileKey();
          if (key == null || !key.equals(pathAttributes.fileKey())) {
            return;
          }
        }

        for (Path entry : entries) {
          Path name = entry.getFileName();
          if (abandoned(name, live)) {
            if (entries instanceof SecureDirectoryStream<Path> secure) {
              removeAbandoned(secure, name);
            } else {
              removeAbandoned(scene.resolve(name));
            }
          }
        }
      }
    } catch (EngineIoException failure) {
      throw failure;
    } catch (DirectoryIteratorException failure) {
      throw new EngineIoException(
          directory, "listing the scene directory", Objects.requireNonNull(failure.getCause()));
    } catch (IOException failure) {
      throw new EngineIoException(directory, "listing the scene directory", failure);
    }
  }

  /// Reads an entry relative to the open directory without following it.
  private static Optional<BasicFileAttributes> entryAttributes(
      SecureDirectoryStream<Path> directory, Path name) throws IOException {
    try {
      return Optional.of(
          directory
              .getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
              .readAttributes());
    } catch (NoSuchFileException missing) {
      return Optional.empty();
    }
  }

  /// Reads a path without following it, treating a missing entry as absent.
  private static Optional<BasicFileAttributes> entryAttributes(Path path) throws IOException {
    try {
      return Optional.of(
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    } catch (NoSuchFileException missing) {
      return Optional.empty();
    }
  }

  /// Removes an abandoned regular file using the opened scene directory.
  private void removeAbandoned(SecureDirectoryStream<Path> entries, Path name)
      throws EngineIoException {
    Optional<BasicFileAttributes> attributes;
    try {
      attributes = entryAttributes(entries, name);
    } catch (IOException failure) {
      throw new EngineIoException(
          directory + "/" + name, "inspecting the scene scratch file", failure);
    }
    if (attributes.isEmpty() || !attributes.orElseThrow().isRegularFile()) {
      return;
    }

    try {
      // A replacement after inspection can be unlinked, but never followed or reached outside
      // this opened directory. Java has no conditional unlink by file type.
      entries.deleteFile(name);
    } catch (IOException failure) {
      throw new EngineIoException(
          directory + "/" + name, "removing the scene scratch file", failure);
    }
  }

  /// Removes an abandoned regular file on a provider without secure directory streams.
  private void removeAbandoned(Path entry) throws EngineIoException {
    Optional<BasicFileAttributes> attributes;
    try {
      attributes = entryAttributes(entry);
    } catch (IOException failure) {
      throw new EngineIoException(
          directory + "/" + entry.getFileName(), "inspecting the scene scratch file", failure);
    }
    if (attributes.isEmpty() || !attributes.orElseThrow().isRegularFile()) {
      return;
    }

    try {
      // Without a secure stream, path-based inspection and deletion cannot prevent replacement
      // races.
      Files.delete(entry);
    } catch (IOException failure) {
      throw new EngineIoException(
          directory + "/" + entry.getFileName(), "removing the scene scratch file", failure);
    }
  }

  /// An unrecognized name or an owner whose existence cannot be established is kept.
  private static boolean abandoned(Path entry, LongPredicate live) {
    var name = SCRATCH.matcher(entry.getFileName().toString());
    if (!name.matches()) {
      return false;
    }
    return deadOwner(name, live).orElse(false);
  }

  /// A malformed number or unavailable process lookup does not establish a dead owner.
  private static Optional<Boolean> deadOwner(Matcher name, LongPredicate live) {
    try {
      long pid = Long.parseLong(name.group(1));
      Long.parseLong(name.group(2));
      Long.parseLong(name.group(3));
      return Optional.of(!live.test(pid));
    } catch (NumberFormatException | SecurityException failure) {
      return Optional.empty();
    }
  }

  /// Writes the bytes of a scene file, in pieces, so that a large tile is never held whole.
  @FunctionalInterface
  interface Content {
    /// Writes the file's bytes to the stream.
    void writeTo(OutputStream out) throws IOException;
  }

  /// The file `<digest>.json` of the folder, relative to the site directory, with `/` between
  /// names.
  static String path(Folder folder, String digest) {
    return path(folder) + "/" + digest + ".json";
  }

  /// The folder, relative to the site directory.
  static String path(Folder folder) {
    return SCENE + "/" + folder.name;
  }

  /// Whether the folder holds a file at `<digest>.json`. A link at the name is no file of the
  /// store, and the write that finds it replaces it.
  boolean holds(Folder folder, String digest) {
    return Files.isRegularFile(site.resolve(file(folder, digest)), LinkOption.NOFOLLOW_LINKS);
  }

  /// The root used by asset paths and relative scene replies.
  Path root() {
    return site;
  }

  /// The selected scene directory relative to the root.
  String directory() {
    return directory;
  }

  /// The selected folder relative to the root.
  String folder(Folder folder) {
    return directory + "/" + folder.name;
  }

  /// The same visible path is returned for a fresh file and a cache hit.
  String file(Folder folder, String digest) {
    return folder(folder) + "/" + digest + ".json";
  }

  /// The first bytes of the file `<digest>.json` of the folder, at most `most` of them, read
  /// without following a link.
  ///
  /// @throws EngineIoException when the file cannot be read
  byte[] start(Folder folder, String digest, int most) throws EngineIoException {
    String path = file(folder, digest);
    try (InputStream in = Files.newInputStream(site.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
      return in.readNBytes(most);
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the scene file", e);
    }
  }

  /// Puts the bytes in the file `<digest>.json` of the folder unless a file is there, and says
  /// where it is and whether it was written. The folders are made when they are missing. The caller
  /// has found that no link is in the way.
  ///
  /// @throws EngineIoException when the file or a folder cannot be written
  public Placed place(Folder folder, String digest, byte[] bytes) throws EngineIoException {
    return place(folder, digest, out -> out.write(bytes));
  }

  /// Puts the bytes the content writes in the file `<digest>.json` of the folder unless a file is
  /// there, as the place of bytes does.
  ///
  /// @throws EngineIoException when the file or a folder cannot be written
  Placed place(Folder folder, String digest, Content content) throws EngineIoException {
    String path = file(folder, digest);
    Path target = site.resolve(path);

    try {
      Files.createDirectories(target.getParent());
      // A link at the file's own name is replaced by the move, not followed.
      if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
        return new Placed(path, false);
      }

      write(site.resolve(directory), target, content);
    } catch (IOException e) {
      throw new EngineIoException(path, "writing the scene file", e);
    }

    return new Placed(path, true);
  }

  /// Writes the content to a scratch file in `directory` and moves it to `target`. The scratch file
  /// is gone however the write ends: moved onto its name, or removed after any failure, a fault of
  /// the content or an interrupt among them, so no reader meets half a file.
  private static void write(Path directory, Path target, Content content) throws IOException {
    Path scratch = SiteDirectory.createScratchFile(directory, scratchPrefix());
    boolean moved = false;
    try {
      try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(scratch))) {
        content.writeTo(out);
      }
      Files.move(scratch, target, StandardCopyOption.ATOMIC_MOVE);
      moved = true;
    } finally {
      // Once moved, the name may already be another write's scratch file, which is not this
      // write's to remove.
      if (!moved) {
        Files.deleteIfExists(scratch);
      }
    }
  }

  /// The process id and a nonnegative write count distinguish scratch names between writers.
  private static String scratchPrefix() {
    return "scratch-"
        + ProcessHandle.current().pid()
        + "-"
        + WRITES.getAndUpdate(count -> count == Long.MAX_VALUE ? 0 : count + 1)
        + "-";
  }
}
