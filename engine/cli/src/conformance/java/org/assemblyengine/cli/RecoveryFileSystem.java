package org.assemblyengine.cli;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Instruments the real filesystem at the scene store boundary.
final class RecoveryFileSystem extends FileSystem {
  private final FileSystem delegate = FileSystems.getDefault();
  private final Provider provider;
  private final List<Provider.ModelStream> modeledStreams = new ArrayList<>();
  private final IOException injected = new AccessDeniedException("injected recovery failure");

  private RecoveryFileSystem(Path control, String mode) {
    provider = new Provider(this, control, mode);
  }

  // The returned path owns the wrapper's lifetime; the wrapper owns no closeable resources.
  @SuppressWarnings("resource")
  static Path wrap(Path site, Path control, String mode) {
    if (mode.equals("normal")) {
      return site;
    }
    return new RecoveryFileSystem(control, mode).path(site);
  }

  static void directoryMoved(Path wrapped, Path moved) {
    RecoveryFileSystem filesystem = (RecoveryFileSystem) wrapped.getFileSystem();
    Path original = nativePath(wrapped).toAbsolutePath().normalize();
    Path destination = nativePath(moved).toAbsolutePath().normalize();
    for (Provider.ModelStream stream : filesystem.modeledStreams) {
      if (stream.directory.equals(original)) {
        stream.directory = destination;
      }
    }
  }

  static IOException injected(Path path) {
    return ((RecoveryFileSystem) path.getFileSystem()).injected;
  }

  private Path path(Path path) {
    return path == null ? null : new WrappedPath(this, path);
  }

  private static Path nativePath(Path path) {
    return path instanceof WrappedPath wrapped ? wrapped.delegate : path;
  }

  private static void signal(Path control, String name, String value) throws IOException {
    Path temporary = control.resolve(name + ".tmp");
    Files.writeString(temporary, value, StandardCharsets.UTF_8);
    Files.move(temporary, control.resolve(name), StandardCopyOption.ATOMIC_MOVE);
  }

  @Override
  public FileSystemProvider provider() {
    return provider;
  }

  @Override
  public void close() throws IOException {}

  @Override
  public boolean isOpen() {
    return delegate.isOpen();
  }

  @Override
  public boolean isReadOnly() {
    return delegate.isReadOnly();
  }

  @Override
  public String getSeparator() {
    return delegate.getSeparator();
  }

  @Override
  public Iterable<Path> getRootDirectories() {
    return () -> wrapIterator(delegate.getRootDirectories().iterator());
  }

  @Override
  public Iterable<FileStore> getFileStores() {
    return delegate.getFileStores();
  }

  @Override
  public Set<String> supportedFileAttributeViews() {
    return delegate.supportedFileAttributeViews();
  }

  @Override
  public Path getPath(String first, String... more) {
    return path(delegate.getPath(first, more));
  }

  @Override
  public PathMatcher getPathMatcher(String syntaxAndPattern) {
    PathMatcher matcher = delegate.getPathMatcher(syntaxAndPattern);
    return path -> matcher.matches(nativePath(path));
  }

  @Override
  public UserPrincipalLookupService getUserPrincipalLookupService() {
    return delegate.getUserPrincipalLookupService();
  }

  @Override
  public WatchService newWatchService() throws IOException {
    return delegate.newWatchService();
  }

  private Iterator<Path> wrapIterator(Iterator<Path> iterator) {
    return new Iterator<>() {
      @Override
      public boolean hasNext() {
        return iterator.hasNext();
      }

      @Override
      public Path next() {
        return path(iterator.next());
      }
    };
  }

  /// Preserves the instrumented filesystem through path operations.
  private static final class WrappedPath implements Path {
    private final RecoveryFileSystem filesystem;
    private final Path delegate;

    private WrappedPath(RecoveryFileSystem filesystem, Path delegate) {
      this.filesystem = filesystem;
      this.delegate = delegate;
    }

    @Override
    public FileSystem getFileSystem() {
      return filesystem;
    }

    @Override
    public boolean isAbsolute() {
      return delegate.isAbsolute();
    }

    @Override
    public Path getRoot() {
      return filesystem.path(delegate.getRoot());
    }

    @Override
    public Path getFileName() {
      return filesystem.path(delegate.getFileName());
    }

    @Override
    public Path getParent() {
      return filesystem.path(delegate.getParent());
    }

    @Override
    public int getNameCount() {
      return delegate.getNameCount();
    }

    @Override
    public Path getName(int index) {
      return filesystem.path(delegate.getName(index));
    }

    @Override
    public Path subpath(int begin, int end) {
      return filesystem.path(delegate.subpath(begin, end));
    }

    @Override
    public boolean startsWith(Path other) {
      return delegate.startsWith(nativePath(other));
    }

    @Override
    public boolean endsWith(Path other) {
      return delegate.endsWith(nativePath(other));
    }

    @Override
    public Path normalize() {
      return filesystem.path(delegate.normalize());
    }

    @Override
    public Path resolve(Path other) {
      return filesystem.path(delegate.resolve(nativePath(other)));
    }

    @Override
    public Path relativize(Path other) {
      return filesystem.path(delegate.relativize(nativePath(other)));
    }

    @Override
    public URI toUri() {
      return delegate.toUri();
    }

    @Override
    public Path toAbsolutePath() {
      return filesystem.path(delegate.toAbsolutePath());
    }

    @Override
    public Path toRealPath(LinkOption... options) throws IOException {
      return filesystem.path(delegate.toRealPath(options));
    }

    @Override
    public java.io.File toFile() {
      return delegate.toFile();
    }

    @Override
    public WatchKey register(
        WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers)
        throws IOException {
      return delegate.register(watcher, events, modifiers);
    }

    @Override
    public Iterator<Path> iterator() {
      return filesystem.wrapIterator(delegate.iterator());
    }

    @Override
    public int compareTo(Path other) {
      return delegate.compareTo(nativePath(other));
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof WrappedPath p
          && filesystem == p.filesystem
          && delegate.equals(p.delegate);
    }

    @Override
    public int hashCode() {
      return delegate.hashCode();
    }

    @Override
    public String toString() {
      return delegate.toString();
    }
  }

  /// Delegates all operations except the instrumented scene operations.
  private static final class Provider extends FileSystemProvider {
    private final RecoveryFileSystem filesystem;
    private final FileSystemProvider delegate = FileSystems.getDefault().provider();
    private final Path control;
    private final String mode;

    private Provider(RecoveryFileSystem filesystem, Path control, String mode) {
      this.filesystem = filesystem;
      this.control = control;
      this.mode = mode;
    }

    @Override
    public String getScheme() {
      return delegate.getScheme();
    }

    @Override
    public FileSystem newFileSystem(URI uri, Map<String, ?> env) throws IOException {
      throw new UnsupportedOperationException();
    }

    @Override
    public FileSystem getFileSystem(URI uri) {
      return filesystem;
    }

    @Override
    public Path getPath(URI uri) {
      return filesystem.path(delegate.getPath(uri));
    }

    @Override
    public SeekableByteChannel newByteChannel(
        Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
        throws IOException {
      return delegate.newByteChannel(nativePath(path), options, attrs);
    }

    @Override
    public FileChannel newFileChannel(
        Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
        throws IOException {
      return delegate.newFileChannel(nativePath(path), options, attrs);
    }

    @Override
    public OutputStream newOutputStream(Path path, OpenOption... options) throws IOException {
      OutputStream out = delegate.newOutputStream(nativePath(path), options);
      if (!mode.equals("writer") || !path.getFileName().toString().startsWith("scratch-")) {
        return out;
      }
      return new PausedOutput(out, nativePath(path), control);
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(
        Path dir, DirectoryStream.Filter<? super Path> filter) throws IOException {
      Path directory = nativePath(dir);
      Path fileName = directory.getFileName();
      String name = fileName == null ? "" : fileName.toString();
      if (refusesListing(name)) {
        throw filesystem.injected;
      }
      DirectoryStream<Path> stream =
          delegate.newDirectoryStream(directory, p -> filter.accept(filesystem.path(p)));
      if (!name.equals("scene")) {
        return wrapListing(stream, directory);
      }

      DirectoryStream<Path> listing = sceneListing(stream, directory);
      try {
        replaceOpenedScene(dir, directory, listing);
      } catch (IOException | RuntimeException failure) {
        try {
          listing.close();
        } catch (IOException closeFailure) {
          failure.addSuppressed(closeFailure);
        }
        throw failure;
      }
      return listing;
    }

    private boolean refusesListing(String name) {
      return switch (mode) {
        case "fail-list" -> name.equals("scene");
        case "search-only-parent" -> name.equals(".ae");
        default -> false;
      };
    }

    private DirectoryStream<Path> sceneListing(DirectoryStream<Path> stream, Path directory) {
      boolean model =
          switch (mode) {
            case "secure-model", "swap-directory-secure" -> true;
            case "fail-delete" -> !(stream instanceof SecureDirectoryStream<?>);
            default -> false;
          };
      if (!model) {
        return wrapListing(stream, directory);
      }
      var listing = new ModelStream(stream, directory);
      filesystem.modeledStreams.add(listing);
      return listing;
    }

    /// The rename lands after the stream opens. A modeled secure stream follows the old directory,
    /// while a path-based lookup still names the replacement.
    private void replaceOpenedScene(Path wrapped, Path directory, DirectoryStream<Path> listing)
        throws IOException {
      Path held = directory.resolveSibling("scene-held");
      switch (mode) {
        case "swap-scene" -> {
          Files.move(directory, held);
          Files.createSymbolicLink(directory, control.resolve("outside"));
        }
        case "swap-directory", "swap-directory-secure", "swap-directory-nonsecure" -> {
          Files.move(directory, held);
          if (listing instanceof ModelStream) {
            directoryMoved(wrapped, held);
          }
          Files.move(control.resolve("outside"), directory);
        }
        default -> {
          // Only the swap scenarios replace the directory.
        }
      }
    }

    private DirectoryStream<Path> wrapListing(DirectoryStream<Path> stream, Path directory) {
      boolean hideSecure =
          switch (mode) {
            case "no-secure", "fail-delete-no-secure", "swap-directory-nonsecure" -> true;
            default -> false;
          };
      if (!hideSecure && stream instanceof SecureDirectoryStream<Path> secure) {
        return new SecureStream(secure, directory);
      }
      return new DirectoryStream<>() {
        @Override
        public Iterator<Path> iterator() {
          return filesystem.wrapIterator(stream.iterator());
        }

        @Override
        public void close() throws IOException {
          stream.close();
        }
      };
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attrs) throws IOException {
      delegate.createDirectory(nativePath(dir), attrs);
    }

    @Override
    public void delete(Path path) throws IOException {
      if ((mode.equals("fail-delete") || mode.equals("fail-delete-no-secure"))
          && path.getFileName().toString().startsWith("scratch-")) {
        throw filesystem.injected;
      }
      delegate.delete(nativePath(path));
    }

    @Override
    public boolean deleteIfExists(Path path) throws IOException {
      if ((mode.equals("fail-delete") || mode.equals("fail-delete-no-secure"))
          && path.getFileName().toString().startsWith("scratch-")) {
        throw filesystem.injected;
      }
      return delegate.deleteIfExists(nativePath(path));
    }

    @Override
    public void copy(Path source, Path target, CopyOption... options) throws IOException {
      delegate.copy(nativePath(source), nativePath(target), options);
    }

    @Override
    public void move(Path source, Path target, CopyOption... options) throws IOException {
      if (mode.equals("writer") && source.getFileName().toString().startsWith("scratch-")) {
        String observed =
            Arrays.asList(options).contains(StandardCopyOption.ATOMIC_MOVE)
                ? "ATOMIC_MOVE"
                : "non-atomic";
        signal(control, "move", observed);
      }
      delegate.move(nativePath(source), nativePath(target), options);
    }

    @Override
    public boolean isSameFile(Path a, Path b) throws IOException {
      return delegate.isSameFile(nativePath(a), nativePath(b));
    }

    @Override
    public boolean isHidden(Path path) throws IOException {
      return delegate.isHidden(nativePath(path));
    }

    @Override
    public FileStore getFileStore(Path path) throws IOException {
      return delegate.getFileStore(nativePath(path));
    }

    @Override
    public void checkAccess(Path path, AccessMode... modes) throws IOException {
      delegate.checkAccess(nativePath(path), modes);
    }

    @Override
    public <V extends FileAttributeView> V getFileAttributeView(
        Path path, Class<V> type, LinkOption... options) {
      return delegate.getFileAttributeView(nativePath(path), type, options);
    }

    @Override
    public <A extends BasicFileAttributes> A readAttributes(
        Path path, Class<A> type, LinkOption... options) throws IOException {
      return delegate.readAttributes(nativePath(path), type, options);
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options)
        throws IOException {
      return delegate.readAttributes(nativePath(path), attributes, options);
    }

    @Override
    public void setAttribute(Path path, String attribute, Object value, LinkOption... options)
        throws IOException {
      delegate.setAttribute(nativePath(path), attribute, value, options);
    }

    @Override
    public void createSymbolicLink(Path link, Path target, FileAttribute<?>... attrs)
        throws IOException {
      delegate.createSymbolicLink(nativePath(link), nativePath(target), attrs);
    }

    @Override
    public Path readSymbolicLink(Path link) throws IOException {
      return filesystem.path(delegate.readSymbolicLink(nativePath(link)));
    }

    /// Models the secure stream contract for controlled renames, not OS race-free behavior.
    private final class ModelStream implements SecureDirectoryStream<Path> {
      private final DirectoryStream<Path> stream;
      private Path directory;

      ModelStream(DirectoryStream<Path> stream, Path directory) {
        this.stream = stream;
        this.directory = directory.toAbsolutePath().normalize();
      }

      private Path entry(Path path) {
        Path name = nativePath(path);
        if (name.isAbsolute()
            || name.getNameCount() != 1
            || name.toString().equals(".")
            || name.toString().equals("..")) {
          throw new IllegalArgumentException("Expected a single relative entry name: " + path);
        }
        return directory.resolve(name);
      }

      @Override
      public Iterator<Path> iterator() {
        return filesystem.wrapIterator(stream.iterator());
      }

      @Override
      public void close() throws IOException {
        filesystem.modeledStreams.remove(this);
        stream.close();
      }

      @Override
      public SecureDirectoryStream<Path> newDirectoryStream(Path path, LinkOption... options) {
        throw new UnsupportedOperationException();
      }

      @Override
      public SeekableByteChannel newByteChannel(
          Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void deleteFile(Path path) throws IOException {
        if (mode.equals("fail-delete") && path.getFileName().toString().startsWith("scratch-")) {
          throw filesystem.injected;
        }
        Path target = entry(path);
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
          throw new java.nio.file.FileSystemException(target.toString(), null, "Is a directory");
        }
        Files.delete(target);
      }

      @Override
      public void deleteDirectory(Path path) {
        throw new UnsupportedOperationException();
      }

      @Override
      public void move(Path source, SecureDirectoryStream<Path> target, Path destination) {
        throw new UnsupportedOperationException();
      }

      @Override
      public <V extends FileAttributeView> V getFileAttributeView(Class<V> type) {
        return attributes(type, null, new LinkOption[0]);
      }

      @Override
      public <V extends FileAttributeView> V getFileAttributeView(
          Path path, Class<V> type, LinkOption... options) {
        entry(path);
        return attributes(type, path, options.clone());
      }

      private <V extends FileAttributeView> V attributes(
          Class<V> type, Path path, LinkOption[] options) {
        if (type != BasicFileAttributeView.class) {
          throw new UnsupportedOperationException();
        }
        BasicFileAttributeView view =
            new BasicFileAttributeView() {
              @Override
              public String name() {
                return "basic";
              }

              @Override
              public BasicFileAttributes readAttributes() throws IOException {
                return Files.readAttributes(
                    path == null ? directory : entry(path), BasicFileAttributes.class, options);
              }

              @Override
              public void setTimes(
                  java.nio.file.attribute.FileTime modified,
                  java.nio.file.attribute.FileTime access,
                  java.nio.file.attribute.FileTime creation) {
                throw new UnsupportedOperationException();
              }
            };
        return type.cast(view);
      }
    }

    /// Keeps secure operations relative to the opened directory while instrumenting recovery.
    private final class SecureStream implements SecureDirectoryStream<Path> {
      private final SecureDirectoryStream<Path> stream;
      private final Path directory;

      SecureStream(SecureDirectoryStream<Path> stream, Path directory) {
        this.stream = stream;
        this.directory = directory;
      }

      @Override
      public Iterator<Path> iterator() {
        return filesystem.wrapIterator(stream.iterator());
      }

      @Override
      public void close() throws IOException {
        stream.close();
      }

      @Override
      public SecureDirectoryStream<Path> newDirectoryStream(Path path, LinkOption... options)
          throws IOException {
        Path child = directory.resolve(nativePath(path));
        SecureDirectoryStream<Path> opened = stream.newDirectoryStream(nativePath(path), options);
        return new SecureStream(opened, child);
      }

      @Override
      public SeekableByteChannel newByteChannel(
          Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs)
          throws IOException {
        return stream.newByteChannel(nativePath(path), options, attrs);
      }

      @Override
      public void deleteFile(Path path) throws IOException {
        if (mode.equals("fail-delete") && path.getFileName().toString().startsWith("scratch-")) {
          throw filesystem.injected;
        }
        stream.deleteFile(nativePath(path));
      }

      @Override
      public void deleteDirectory(Path path) throws IOException {
        stream.deleteDirectory(nativePath(path));
      }

      @Override
      public void move(Path source, SecureDirectoryStream<Path> target, Path destination)
          throws IOException {
        SecureStream other = (SecureStream) target;
        stream.move(nativePath(source), other.stream, nativePath(destination));
      }

      @Override
      public <V extends FileAttributeView> V getFileAttributeView(Class<V> type) {
        return stream.getFileAttributeView(type);
      }

      @Override
      public <V extends FileAttributeView> V getFileAttributeView(
          Path path, Class<V> type, LinkOption... options) {
        return stream.getFileAttributeView(nativePath(path), type, options);
      }
    }
  }

  /// Stops after the first sixteen bytes reach the actual scratch file.
  private static final class PausedOutput extends FilterOutputStream {
    private final Path scratch;
    private final Path control;
    private int written;

    private PausedOutput(OutputStream output, Path scratch, Path control) {
      super(output);
      this.scratch = scratch;
      this.control = control;
    }

    @Override
    public void write(int value) throws IOException {
      write(new byte[] {(byte) value}, 0, 1);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
      if (written < 16) {
        int first = Math.min(length, 16 - written);
        out.write(bytes, offset, first);
        written += first;
        offset += first;
        length -= first;
        if (written == 16) {
          out.flush();
          pauseAfterWritingPrefix();
        }
      }
      out.write(bytes, offset, length);
    }

    private void pauseAfterWritingPrefix() throws IOException {
      Path resume = control.resolve("resume");
      try (WatchService watcher = control.getFileSystem().newWatchService()) {
        // Register before publishing the scratch checkpoint so a fast resume cannot be missed.
        control.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
        signal(control, "scratch", scratch.toAbsolutePath().toString());
        while (!Files.exists(resume)) {
          WatchKey key = watcher.take();
          key.pollEvents();
          if (!key.reset()) {
            throw new IOException("Writer control directory is no longer watched: " + control);
          }
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while waiting to resume writer", e);
      }
    }
  }
}
