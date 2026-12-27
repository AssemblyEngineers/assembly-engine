package org.assemblyengine.cli;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;

/// Pins a solver store or job directory. All operations name direct children, never mutable
/// ancestors.
interface StoreDirectory extends Closeable {
  /// Opens the trusted site and selects the provider's descriptor-relative implementation.
  @SuppressWarnings({
    "StreamResourceLeak",
    "resource"
  }) // Ownership transfers to Jdk; the fallback closes it here.
  static StoreDirectory open(Path site) throws IOException {
    var stream = Files.newDirectoryStream(site);
    if (stream instanceof SecureDirectoryStream<Path> secure) return new Jdk(secure);
    stream.close();
    if (!System.getProperty("os.name").equals("Linux"))
      throw new IOException("cannot pin solver directory");
    return new LinuxStoreDirectory(StoreDescriptor.root(site));
  }

  /// Accepts a single relative name; even a caller error must not escape the parent.
  static Path name(Path name) throws IOException {
    if (name.isAbsolute()
        || name.getNameCount() != 1
        || name.toString().isEmpty()
        || name.toString().equals(".")
        || name.toString().equals("..")) throw new IOException("invalid solver directory entry");
    return name;
  }

  /// Opens one pinned child without following links.
  StoreDirectory child(Path name) throws IOException;

  /// Returns the first immediate directory outside the named set, or the empty string.
  String firstDirectoryOutside(Set<String> names) throws IOException;

  /// Uses the pinned parent for no-follow attributes, not a path returned by the listing.
  static String firstDirectoryOutside(
      StoreDirectory parent, Iterable<Path> entries, Set<String> names) throws IOException {
    String first = "";
    for (Path entry : entries) {
      Path leaf = entry.getFileName();
      String name = leaf.toString();
      if (!names.contains(name)
          && (first.isEmpty() || CodePointOrder.INSTANCE.compare(name, first) < 0)
          && parent.attributes(leaf).isDirectory()) first = name;
    }
    return first;
  }

  /// Verifies that a newly reserved companion directory has no entries.
  boolean isEmpty() throws IOException;

  /// Reads attributes of the entry itself, not of a link target.
  BasicFileAttributes attributes(Path name) throws IOException;

  /// Only an absent directory entry is empty. A dangling link still has its own attributes.
  default Optional<BasicFileAttributes> entry(Path name) throws IOException {
    try {
      return Optional.of(attributes(name));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    }
  }

  /// Opens a file with the caller's no-follow read or create-new write options.
  SeekableByteChannel channel(Path name, Set<OpenOption> options) throws IOException;

  /// Creates one named directory in this pinned parent.
  void createChild(Path parent, Path child) throws IOException;

  /// Removes one named entry that is not a directory, a link itself rather than its target.
  void deleteFile(Path name) throws IOException;

  /// Renames an entry over another in the same pinned directory, without opening either target.
  void replace(Path source, Path destination) throws IOException;

  /// Removes one named directory, which has to be empty.
  void deleteDirectory(Path name) throws IOException;

  /// The JDK implements these operations with a directory handle on supported providers.
  record Jdk(SecureDirectoryStream<Path> directory) implements StoreDirectory {
    @Override
    public StoreDirectory child(Path name) throws IOException {
      return new Jdk(directory.newDirectoryStream(name(name), NOFOLLOW_LINKS));
    }

    @Override
    public String firstDirectoryOutside(Set<String> names) throws IOException {
      return StoreDirectory.firstDirectoryOutside(this, directory, names);
    }

    @Override
    public boolean isEmpty() {
      return !directory.iterator().hasNext();
    }

    @Override
    public BasicFileAttributes attributes(Path name) throws IOException {
      var view =
          directory.getFileAttributeView(name(name), BasicFileAttributeView.class, NOFOLLOW_LINKS);
      return view.readAttributes();
    }

    @Override
    public SeekableByteChannel channel(Path name, Set<OpenOption> options) throws IOException {
      return directory.newByteChannel(name(name), options);
    }

    @Override
    public void createChild(Path parent, Path child) throws IOException {
      CompanionDirectory.createPinned(parent, directory, child);
    }

    @Override
    public void deleteFile(Path name) throws IOException {
      directory.deleteFile(name(name));
    }

    @Override
    public void replace(Path source, Path destination) throws IOException {
      directory.move(name(source), directory, name(destination));
    }

    @Override
    public void deleteDirectory(Path name) throws IOException {
      directory.deleteDirectory(name(name));
    }

    @Override
    public void close() throws IOException {
      directory.close();
    }
  }
}
