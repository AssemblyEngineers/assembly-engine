package org.assemblyengine.cli;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.SPARSE;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandleProxies;
import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins the private store's capture, confinement, digests and prospective count limit.
class SolverStoreTest {
  private static final String COMPONENT = "fixture.transport";
  private static final String STORE = "data/stores/" + COMPONENT;
  private static final String EMPTY =
      "sha256:4f53cda18c2baa0c0354bb5f9a3ecbe5ed12ab4d8e11ba873c2f11161202b945";
  private static final int MAX_FILES = 1_024;
  private static final long MAX_FILE_BYTES = 67_108_864;

  @TempDir Path site;

  @ParameterizedTest
  @ValueSource(strings = {"Data/stores", "data/Stores"})
  void retainedBindingsCannotAuthorizeAMisspelledStore(String spelling) throws IOException {
    Files.createDirectories(site.resolve(spelling).resolve(COMPONENT));
    var refusal = SolverStore.admission(site, COMPONENT, List.of()).orElseThrow();
    assertEquals("AE2343", refusal.code().text());
    assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
  }

  @Test
  void finalStoreScanReadsEachSameSizeFileOnceAndStreamsOnlyAMismatch() throws IOException {
    var store = Files.createDirectories(site.resolve(STORE));
    int count = 16;
    int size = 65_537;
    for (int i = 0; i < count; i++) {
      byte[] bytes = new byte[size];
      bytes[size - 1] = (byte) i;
      Files.write(store.resolve("item" + i), bytes);
    }
    Engine.sharingPhysicalReplay(() -> {
      var initial = SolverStore.capture(site, COMPONENT).fingerprint();
      var read = new AtomicInteger();
      var checked =
          ScopedValue.where(StoreDescriptor.READ_BYTES, read::addAndGet)
              .call(() -> SolverStore.fingerprint(site, COMPONENT));
      assertEquals(initial, checked);
      assertEquals(count * size, read.get());

      var changed = new byte[size];
      changed[size - 1] = 99;
      Files.write(store.resolve("item0"), changed);
      read.set(0);
      var fresh =
          ScopedValue.where(StoreDescriptor.READ_BYTES, read::addAndGet)
              .call(() -> SolverStore.fingerprint(site, COMPONENT));
      assertNotEquals(initial, fresh);
      assertEquals((count + 1) * size, read.get());
      return null;
    });
  }

  @Test
  void capturesOnlyTheComponentsStoreAndKeepsItsOriginalBytes() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Path sibling = Files.createDirectories(site.resolve("data/stores/fixture.roads"));
    Files.createFile(sibling.resolve("outside.bin"));
    Files.createFile(store.resolve("index"));
    Files.writeString(store.resolve("ground.bin"), "old", StandardCharsets.UTF_8);

    SolverStore captured = SolverStore.capture(site, COMPONENT);

    assertEquals(COMPONENT, captured.component());
    assertEquals(
        List.of(StoreName.parse("ground.bin"), StoreName.parse("index")), captured.names());
    assertThrows(
        UnsupportedOperationException.class, () -> captured.names().add(StoreName.parse("later")));
    // The canonical array hashes ground.bin's exact bytes first, then the empty index.
    assertEquals(
        "sha256:dab45980ddb2f0704204cb74a1379cd07bbf37e0d2974fbbeb623a27bc67322c",
        captured.fingerprint());
    assertEquals(captured.fingerprint(), SolverStore.fingerprint(site, COMPONENT));

    Files.writeString(store.resolve("ground.bin"), "new", StandardCharsets.UTF_8);
    Files.createFile(store.resolve("later"));
    var first = captured.file(StoreName.parse("ground.bin")).orElseThrow();
    assertThrows(ReadOnlyBufferException.class, () -> first.put((byte) 0));
    first.get();

    assertEquals(bytes("old"), captured.file(StoreName.parse("ground.bin")).orElseThrow());
    assertEquals(Optional.empty(), captured.file(StoreName.parse("later")));
    assertEquals(Optional.empty(), captured.file(StoreName.parse("outside.bin")));
    assertNotEquals(captured.fingerprint(), SolverStore.fingerprint(site, COMPONENT));
  }

  @Test
  void absentAncestorsAndAnEmptyStoreHaveTheSameIdentity() throws IOException {
    SolverStore absent = SolverStore.capture(site, COMPONENT);
    Files.createDirectories(site.resolve(STORE));

    assertTrue(absent.names().isEmpty());
    assertEquals(EMPTY, absent.fingerprint());
    assertEquals(EMPTY, SolverStore.fingerprint(site, COMPONENT));
    assertThrows(IllegalArgumentException.class, () -> StoreName.parse("../outside"));
    assertThrows(NullPointerException.class, () -> absent.file(null));
    assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, "../transport"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data", "data/stores", STORE})
  void ordinaryFilesCannotStandForMissingStoreDirectories(String path) throws IOException {
    Path entry = site.resolve(path);
    Files.createDirectories(entry.getParent());
    Files.createFile(entry);
    assertThrows(IOException.class, () -> SolverStore.fingerprint(site, COMPONENT));
  }

  @Test
  void emptyOwnedDirectoryChangesTheGuardButIsNotAReadableFile() throws IOException {
    var store = Files.createDirectories(site.resolve(STORE));
    var owner = Files.createDirectory(store.resolve("hill"));
    var capture = SolverStore.capture(site, COMPONENT);
    assertTrue(capture.names().isEmpty());
    assertNotEquals(EMPTY, capture.fingerprint());
    assertEquals(capture.fingerprint(), SolverStore.fingerprint(site, COMPONENT));
    Files.move(owner, store.resolve("valley"));
    assertNotEquals(capture.fingerprint(), SolverStore.fingerprint(site, COMPONENT));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data", "data/stores", STORE})
  void symlinkedAncestorsAreNotTraversed(String linkName) throws IOException {
    Path outside = Files.createDirectory(site.resolve("outside"));
    Path link = site.resolve(linkName);
    Files.createDirectories(link.getParent());
    Files.createSymbolicLink(link, outside);

    assertThrows(IOException.class, () -> SolverStore.capture(site, COMPONENT));
    assertThrows(IOException.class, () -> SolverStore.fingerprint(site, COMPONENT));
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae", ".ae/jobs", ".ae/jobs/example"})
  void linkedJobAncestorsRefuseReservationBeforeAnyArtifactsAreCreated(String ancestor)
      throws IOException {
    Path workspace = Path.of(".ae/jobs/example");
    Path link = Path.of(ancestor);
    Path substitute = Files.createDirectory(site.resolve("other"));
    Path untouched = Files.createDirectories(substitute.resolve(link.relativize(workspace)));
    Files.createDirectories(site.resolve(link).getParent());
    Files.createSymbolicLink(site.resolve(link), substitute);

    assertThrows(
        IOException.class,
        () -> {
          try (var pinned = CompanionDirectory.openJob(site, Path.of("example"))) {
            pinned.createChild(site.resolve(workspace), Path.of("store"));
          }
        });
    try (var entries = Files.list(untouched)) {
      assertEquals(List.of(), entries.toList());
    }
  }

  @Test
  void replacingAnAncestorCannotRedirectAnOpenDirectory() throws IOException {
    Path live = Files.createDirectory(site.resolve("live"));
    Files.createDirectory(live.resolve("child"));
    Path outside = Files.createDirectory(site.resolve("outside"));
    Files.createDirectory(outside.resolve("child"));
    try (var root = StoreDirectory.open(site);
        var parent = root.child(Path.of("live"))) {
      Path moved = Files.move(live, site.resolve("moved"));
      Files.createSymbolicLink(live, outside);
      try (var child = parent.child(Path.of("child"));
          var file =
              child.channel(
                  Path.of("marker"),
                  Set.of(CREATE_NEW, WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS))) {
        file.write(ByteBuffer.wrap(new byte[] {1}));
      }
      assertTrue(Files.exists(moved.resolve("child/marker")));
      assertTrue(Files.notExists(outside.resolve("child/marker")));
      assertThrows(IOException.class, () -> root.child(Path.of("live")).close());
    }
  }

  @Test
  void aFileSwappedForALinkAfterInspectionIsNotOpened() throws IOException {
    Path file = Files.createFile(site.resolve("entry"));
    Path other = Files.writeString(site.resolve("other"), "unchanged");
    try (var directory = StoreDirectory.open(site)) {
      Path entry = Path.of("entry");
      assertTrue(directory.attributes(entry).isRegularFile());
      Files.delete(file);
      Files.createSymbolicLink(file, other);
      assertThrows(
          IOException.class,
          () ->
              directory
                  .channel(
                      entry,
                      Set.of(
                          java.nio.file.StandardOpenOption.READ,
                          java.nio.file.LinkOption.NOFOLLOW_LINKS))
                  .close());
      assertThrows(
          IOException.class,
          () ->
              directory
                  .channel(
                      entry, Set.of(CREATE_NEW, WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                  .close());
    }
    assertEquals("unchanged", Files.readString(other));
  }

  @Test
  void refusesEvenDanglingFileLinksInsteadOfTreatingThemAsAbsent() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Files.createSymbolicLink(store.resolve("link.bin"), site.resolve("absent"));

    assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
    assertThrows(IllegalArgumentException.class, () -> SolverStore.fingerprint(site, COMPONENT));
  }

  @Test
  void refusesAnUnconnectedFifoWithoutWaitingDuringCaptureOrRecheck() throws Exception {
    Path store = Files.createDirectories(site.resolve(STORE));
    Path fifo = store.resolve("entry");
    assertEquals(0, new ProcessBuilder("mkfifo", fifo.toString()).start().waitFor());

    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
          assertThrows(
              IllegalArgumentException.class, () -> SolverStore.fingerprint(site, COMPONENT));

          // A new regular file at the old name cannot make the opened FIFO acceptable.
          try (var directory = StoreDescriptor.root(store);
              var opened = directory.entry(Path.of("entry"))) {
            Files.move(fifo, store.resolve("moved"));
            Files.writeString(fifo, "original");
            assertThrows(IllegalArgumentException.class, () -> opened.regularChannel().close());
          }
          // Replacing a regular file's name with the FIFO must not redirect a read or make it wait.
          try (var directory = StoreDescriptor.root(store);
              var opened = directory.entry(Path.of("entry"))) {
            Files.move(store.resolve("moved"), fifo, StandardCopyOption.REPLACE_EXISTING);
            try (var channel = opened.regularChannel()) {
              var content = ByteBuffer.allocate(8);
              assertEquals(content.capacity(), channel.read(content));
              assertEquals(bytes("original"), content.flip());
            }
          }
        });
  }

  @Test
  void aHeldDirectoryListsItsOwnEntriesAfterItsPathNamesAnother() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Files.createFile(store.resolve("held.bin"));
    Files.createFile(store.resolve("other.bin"));

    try (var directory = StoreDescriptor.root(store)) {
      Files.move(store, site.resolve("moved"));
      Files.createDirectory(store);
      Files.createFile(store.resolve("replacement.bin"));

      var names = new ArrayList<String>();
      directory.list(name -> names.add(name.toString()));
      assertEquals(List.of("held.bin", "other.bin"), names.stream().sorted().toList());
    }
  }

  @Test
  void aNameThatIsNotAsciiIsRefusedAndItsListingIsReleased() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Files.createFile(store.resolve("café"));
    Set<Long> inodes = Set.of((Long) Files.getAttribute(store, "unix:ino"));
    long before = openStoreDescriptors(inodes);

    for (int pass = 0; pass < 3; pass++) {
      assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
      assertThrows(IllegalArgumentException.class, () -> SolverStore.fingerprint(site, COMPONENT));
    }
    assertEquals(before, openStoreDescriptors(inodes));
  }

  @Test
  void anOpenedEntryKeepsItsOwnTypeAfterItsNameIsReplaced() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Files.createDirectory(store.resolve("owner"));
    Files.writeString(store.resolve("file"), "bytes", StandardCharsets.UTF_8);

    try (var directory = StoreDescriptor.root(store);
        var owner = directory.entry(Path.of("owner"));
        var file = directory.entry(Path.of("file"))) {
      Files.move(store.resolve("owner"), store.resolve("swap"));
      Files.move(store.resolve("file"), store.resolve("owner"));
      Files.move(store.resolve("swap"), store.resolve("file"));

      assertTrue(owner.isDirectory());
      assertFalse(file.isDirectory());
      try (var channel = file.regularChannel()) {
        assertEquals(5, channel.size());
      }
      assertThrows(IllegalArgumentException.class, () -> owner.regularChannel().close());
    }
  }

  @Test
  void componentFilesHaveNoOwnerEvenWithNoElementsInTheBinding() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Files.createFile(store.resolve("hill"));
    Files.createFile(store.resolve("hill.bin"));
    assertTrue(SolverStore.admission(site, COMPONENT, List.of()).isEmpty());
  }

  @Test
  void prospectiveFileDirectoryCollisionsNameBothPathsInEitherOrder() throws IOException {
    var capture = SolverStore.capture(site, COMPONENT);
    var element = new Name("hill");
    var flat = new StoreFile(StoreName.parse("hill"), bytes("component"));
    var owned = new StoreFile(StoreName.parse("hill/ground.bin"), bytes("owned"));
    capture.check(element, List.of(flat));
    for (var files : List.of(List.of(flat, owned), List.of(owned, flat))) {
      var error = assertThrows(IllegalArgumentException.class, () -> capture.check(element, files));
      assertEquals("solver store file hill conflicts with directory hill/", error.getMessage());
    }
    assertThrows(
        IllegalArgumentException.class, () -> capture.check(new Name("other"), List.of(owned)));
  }

  @Test
  void capturesAndRefusalsReleaseEveryStoreDescriptor() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    Path file = Files.createFile(store.resolve("data"));
    var inodes = new HashSet<Long>();
    for (Path path : List.of(site, store.getParent().getParent(), store.getParent(), store, file)) {
      inodes.add((Long) Files.getAttribute(path, "unix:ino"));
    }
    long before = openStoreDescriptors(inodes);
    // A live handle must be visible to the counter on this platform.
    try (var directory = StoreDescriptor.root(store)) {
      assertTrue(directory.isDirectory());
      assertEquals(before + 1, openStoreDescriptors(inodes));
    }

    for (int pass = 0; pass < 3; pass++) {
      SolverStore.capture(site, COMPONENT);
      SolverStore.fingerprint(site, COMPONENT);
      SolverStore.capture(site, "missing");
      Path invalid = Files.createDirectory(store.resolve("invalid"));
      Path deeper = Files.createDirectory(invalid.resolve("deeper"));
      inodes.add((Long) Files.getAttribute(invalid, "unix:ino"));
      // The refused entry is opened before it is refused, so its release is counted too.
      inodes.add((Long) Files.getAttribute(deeper, "unix:ino"));
      try {
        assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
        assertThrows(
            IllegalArgumentException.class, () -> SolverStore.fingerprint(site, COMPONENT));
      } finally {
        Files.delete(invalid.resolve("deeper"));
        Files.delete(invalid);
      }
      assertEquals(before, openStoreDescriptors(inodes));
    }
  }

  /// Counts this process's descriptors that hold one of the inodes. It calls fstat on each
  /// descriptor number instead of looking up `/dev/fd` names, which Darwin can fail to resolve
  /// while other processes look up the same numbers.
  private static long openStoreDescriptors(Set<Long> inodes) {
    try (var arena = Arena.ofConfined()) {
      var buffer = arena.allocate(DescriptorTable.STAT_BYTES, Long.BYTES);
      long count = 0;
      int size = DescriptorTable.SIZE.getAsInt();
      for (int fd = 0; fd < size; fd++) {
        if (DescriptorTable.FSTAT.stat(fd, buffer) != 0) continue;
        if (inodes.contains(buffer.get(JAVA_LONG, DescriptorTable.INODE))) count++;
      }
      return count;
    }
  }

  /// The libc calls the descriptor count makes, bound for the test alone.
  private static final class DescriptorTable {
    // st_ino is the eight bytes at offset 8 of Darwin's 64-bit inode stat and of Linux's arm64
    // and amd64 stat; 144 bytes holds the largest of them.
    private static final long INODE = 8;
    private static final long STAT_BYTES = 144;
    private static final Linker LINKER = Linker.nativeLinker();
    private static final IntSupplier SIZE =
        bind(IntSupplier.class, "getdtablesize", FunctionDescriptor.of(JAVA_INT));
    private static final Stat FSTAT = fstat();

    /// Binds fstat, or glibc's `__fxstat` with its layout version where glibc before 2.33 lacks it.
    private static Stat fstat() {
      boolean mac = System.getProperty("os.name").equals("Mac OS X");
      boolean intel = !System.getProperty("os.arch").equals("aarch64");
      String name = mac && intel ? "fstat$INODE64" : "fstat";
      if (mac || LINKER.defaultLookup().find(name).isPresent()) {
        return bind(Stat.class, name, FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));
      }
      int version = intel ? 1 : 0;
      VersionedStat versioned =
          bind(
              VersionedStat.class,
              "__fxstat",
              FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS));
      return (fd, buffer) -> versioned.stat(version, fd, buffer);
    }

    /// Adapts a libc symbol to a typed interface.
    @SuppressWarnings("restricted") // Each function is bound to its exact C signature above.
    private static <T> T bind(Class<T> type, String name, FunctionDescriptor signature) {
      return MethodHandleProxies.asInterfaceInstance(
          type, LINKER.downcallHandle(LINKER.defaultLookup().findOrThrow(name), signature));
    }

    private DescriptorTable() {}
  }

  /// Signature of fstat.
  public interface Stat {
    /// Fills a `struct stat` for a descriptor number, or fails if it is not open.
    int stat(int fd, MemorySegment buffer);
  }

  /// Signature of glibc's `__fxstat`.
  public interface VersionedStat {
    /// Fills the `struct stat` of the given layout version for a descriptor number.
    int stat(int version, int fd, MemorySegment buffer);
  }

  @Test
  void detectsChangesPastTheFirstReadBlockWithoutChangingTheCapture() throws IOException {
    final int lastByte = 65_536;
    Path store = Files.createDirectories(site.resolve(STORE));
    var payload = new byte[lastByte + 1];
    payload[lastByte] = 1;
    Path file = Files.write(store.resolve("data.bin"), payload);

    SolverStore captured = SolverStore.capture(site, COMPONENT);

    assertEquals(
        ByteBuffer.wrap(payload), captured.file(StoreName.parse("data.bin")).orElseThrow());
    assertEquals(captured.fingerprint(), SolverStore.fingerprint(site, COMPONENT));

    payload[lastByte] = 2;
    Files.write(file, payload);

    assertNotEquals(captured.fingerprint(), SolverStore.fingerprint(site, COMPONENT));
    var original = captured.file(StoreName.parse("data.bin")).orElseThrow();
    assertEquals((byte) 1, original.get(lastByte));
  }

  @Test
  void refusesOversizedFilesInBothReadModes() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    try (var channel =
        Files.newByteChannel(store.resolve("large.bin"), Set.of(CREATE_NEW, WRITE, SPARSE))) {
      channel.position(MAX_FILE_BYTES);
      channel.write(bytes("x"));
    }

    assertThrows(IllegalArgumentException.class, () -> SolverStore.capture(site, COMPONENT));
    assertThrows(IllegalArgumentException.class, () -> SolverStore.fingerprint(site, COMPONENT));
  }

  @Test
  void aFullStoreAllowsReplacementButNotCreation() throws IOException {
    Path store = Files.createDirectories(site.resolve(STORE));
    for (int index = 0; index < MAX_FILES; index++) {
      Files.createFile(store.resolve("file" + index));
    }
    SolverStore captured = SolverStore.capture(site, COMPONENT);
    var replacement = new StoreFile(StoreName.parse("file0"), bytes("replacement"));
    var addition = new StoreFile(StoreName.parse("new"), bytes(""));
    var element = new Name("hill");

    captured.check(element, List.of(replacement));
    var failure =
        assertThrows(
            IllegalArgumentException.class, () -> captured.check(element, List.of(addition)));
    assertEquals("invalid solver store", failure.getMessage());
  }

  private static ByteBuffer bytes(String text) {
    return ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
  }
}
