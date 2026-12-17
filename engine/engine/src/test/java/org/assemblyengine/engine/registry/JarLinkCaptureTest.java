package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the evidence that an editor records while a locked archive link changes target.
class JarLinkCaptureTest {
  private static final Path FIXTURE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components", "fresh-load");

  @TempDir Path directory;
  private Path site;
  private Path link;
  private Path locked;
  private Path other;
  private EditorResult.Input lockedInput;

  @BeforeEach
  void installLockedArchive() throws IOException {
    Path root = directory.toRealPath();
    site = Files.createDirectory(root.resolve("site"));
    Path lock = Files.copy(FIXTURE.resolve("ae.lock"), site.resolve("ae.lock"));
    Files.writeString(
        site.resolve("site.ae"),
        """
        site example {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);

    Fingerprint fingerprint =
        new Fingerprint(Engine.capturedComponents(Files.readAllBytes(lock)).get("fixture.fresh"));
    link = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(link.getParent());
    locked = Files.copy(FIXTURE.resolve(Jar.path(fingerprint)), root.resolve("locked.jar"));
    other = Files.writeString(root.resolve("other.jar"), "different archive bytes");
    lockedInput =
        new EditorResult.Input("jar", locked.toUri().toString(), Optional.of(fingerprint.digits()));
  }

  @Test
  void compiledCheckpointNamesTheArchiveWhoseFingerprintPassed() throws IOException {
    try (var filesystem = retargeting(locked, other, Retarget.AFTER_RESOLUTION)) {
      var result = new Engine(filesystem.site()).compileForEditor(EditorInputs.NONE, Map.of());

      assertEquals(other, link.toRealPath());
      assertEquals(List.of(lockedInput), jars(result.bound().orElseThrow().inputs()));
    }
  }

  @Test
  void captureWithoutLoadingNamesTheArchiveWhoseBytesWereRead() throws IOException {
    try (var filesystem = retargeting(other, locked, Retarget.BEFORE_RESOLUTION)) {
      var capture = new Engine(filesystem.site()).captureForEditor(EditorInputs.NONE, Map.of());

      assertEquals(locked, link.toRealPath());
      assertEquals(List.of(lockedInput), jars(capture.inputs()));
    }
  }

  @Test
  void bothEditorPathsRecordTheAbsentExternalTargetOfADanglingLink() throws IOException {
    Files.createSymbolicLink(link, locked);
    Files.delete(locked);
    var engine = new Engine(site);

    var capture = engine.captureForEditor(EditorInputs.NONE, Map.of());
    var compile = engine.compileForEditor(EditorInputs.NONE, Map.of());

    var expected =
        List.of(new EditorResult.Input("jar", locked.toUri().toString(), Optional.empty()));
    assertEquals(expected, jars(capture.inputs()));
    assertEquals(expected, jars(compile.registryInputs()));
  }

  private static List<EditorResult.Input> jars(List<EditorResult.Input> inputs) {
    return inputs.stream().filter(input -> input.kind().equals("jar")).toList();
  }

  private LinkFileSystem retargeting(Path initial, Path replacement, Retarget when)
      throws IOException {
    Files.createSymbolicLink(link, initial);
    Path pending = Files.createSymbolicLink(link.resolveSibling("replacement"), replacement);
    return new LinkFileSystem(site, link, pending, when);
  }

  /// The side of native resolution on which the replacement becomes visible.
  private enum Retarget {
    BEFORE_RESOLUTION,
    AFTER_RESOLUTION
  }

  /// Only the locked link's native resolution has a barrier. Every path lookup still uses disk.
  private static final class LinkFileSystem extends FileSystem {
    private final Path site;
    private final Path link;
    private final Path pending;
    private final Retarget when;
    private final FileSystemProvider provider;

    LinkFileSystem(Path site, Path link, Path pending, Retarget when) {
      this.site = site;
      this.link = link;
      this.pending = pending;
      this.when = when;
      this.provider = new LinkProvider(site, link);
    }

    Path site() {
      return wrap(site);
    }

    private Path wrap(Path path) {
      return (Path)
          Proxy.newProxyInstance(
              Path.class.getClassLoader(),
              new Class<?>[] {Path.class},
              (_, method, args) -> {
                if (method.getName().equals("getFileSystem")) return this;
                if (method.getName().equals("toRealPath") && path.equals(link)) {
                  return resolveAtBarrier((LinkOption[]) args[0]);
                }
                try {
                  Object result = method.invoke(path, args);
                  return link.equals(result) ? wrap(link) : result;
                } catch (InvocationTargetException failure) {
                  throw failure.getCause();
                }
              });
    }

    private Path resolveAtBarrier(LinkOption[] options) throws IOException {
      if (when == Retarget.BEFORE_RESOLUTION) retarget();
      Path resolved = link.toRealPath(options);
      if (when == Retarget.AFTER_RESOLUTION) retarget();
      return resolved;
    }

    private void retarget() throws IOException {
      Files.move(
          pending, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public FileSystemProvider provider() {
      return provider;
    }

    @Override
    public void close() {}

    @Override
    public boolean isOpen() {
      return true;
    }

    @Override
    public boolean isReadOnly() {
      return true;
    }

    @Override
    public String getSeparator() {
      return site.getFileSystem().getSeparator();
    }

    @Override
    public Iterable<Path> getRootDirectories() {
      throw new UnsupportedOperationException();
    }

    @Override
    public Iterable<FileStore> getFileStores() {
      throw new UnsupportedOperationException();
    }

    @Override
    public Set<String> supportedFileAttributeViews() {
      return site.getFileSystem().supportedFileAttributeViews();
    }

    @Override
    public Path getPath(String first, String... more) {
      throw new UnsupportedOperationException();
    }

    @Override
    public PathMatcher getPathMatcher(String syntaxAndPattern) {
      throw new UnsupportedOperationException();
    }

    @Override
    public UserPrincipalLookupService getUserPrincipalLookupService() {
      throw new UnsupportedOperationException();
    }

    @Override
    public WatchService newWatchService() {
      throw new UnsupportedOperationException();
    }
  }

  /// Delegates the editor's directory and attribute queries on the two wrapped paths.
  private static final class LinkProvider extends FileSystemProvider {
    private final Path site;
    private final Path link;

    LinkProvider(Path site, Path link) {
      this.site = site;
      this.link = link;
    }

    private Path nativePath(Path path) {
      return path.toString().equals(site.toString()) ? site : link;
    }

    @Override
    public <A extends BasicFileAttributes> A readAttributes(
        Path path, Class<A> type, LinkOption... options) throws IOException {
      return Files.readAttributes(nativePath(path), type, options);
    }

    @Override
    public DirectoryStream<Path> newDirectoryStream(
        Path dir, DirectoryStream.Filter<? super Path> filter) throws IOException {
      Path actual = nativePath(dir);
      return actual.getFileSystem().provider().newDirectoryStream(actual, filter);
    }

    @Override
    public void checkAccess(Path path, AccessMode... modes) throws IOException {
      Path actual = nativePath(path);
      actual.getFileSystem().provider().checkAccess(actual, modes);
    }

    @Override
    public String getScheme() {
      return "file";
    }

    @Override
    public FileSystem newFileSystem(URI uri, Map<String, ?> environment) {
      throw new UnsupportedOperationException();
    }

    @Override
    public FileSystem getFileSystem(URI uri) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Path getPath(URI uri) {
      throw new UnsupportedOperationException();
    }

    @Override
    public SeekableByteChannel newByteChannel(
        Path path, Set<? extends OpenOption> options, FileAttribute<?>... attributes) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void createDirectory(Path dir, FileAttribute<?>... attributes) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void delete(Path path) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void copy(Path source, Path target, CopyOption... options) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void move(Path source, Path target, CopyOption... options) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean isSameFile(Path path, Path other) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean isHidden(Path path) {
      throw new UnsupportedOperationException();
    }

    @Override
    public FileStore getFileStore(Path path) {
      throw new UnsupportedOperationException();
    }

    @Override
    public <V extends FileAttributeView> V getFileAttributeView(
        Path path, Class<V> type, LinkOption... options) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
      throw new UnsupportedOperationException();
    }
  }
}
