package org.assemblyengine.cli;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED;

import java.io.Closeable;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandleProxies;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.NonWritableChannelException;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;

/// An owned descriptor. Its type, size, bytes and directory entries are read through the descriptor
/// itself, so they describe the object that was opened even if its last name is removed or
/// replaced. Each descendant open names one entry of its held parent.
final class StoreDescriptor implements Closeable {
  static final ScopedValue<java.util.function.IntConsumer> READ_BYTES = ScopedValue.newInstance();
  private static final int ENOENT = 2;
  private static final int F_SETFL = 4;
  private static final int SEEK_SET = 0;
  private static final int SEEK_CUR = 1;
  private static final int TYPE_BITS = 0170000;
  private static final int DIRECTORY = 0040000;
  private static final int REGULAR = 0100000;
  private static final int MAX_READ_BYTES = 65_536;
  private static final Path SELF = Path.of(".");
  private final Platform platform;
  private final int fd;
  private boolean closed;

  private StoreDescriptor(Platform platform, int fd) {
    this.platform = platform;
    this.fd = fd;
  }

  /// Only the site is trusted by pathname; all child names are opened with O_NOFOLLOW.
  static StoreDescriptor root(Path site) throws IOException {
    String os = System.getProperty("os.name");
    String arch = System.getProperty("os.arch");
    Platform platform =
        Platform.host()
            .orElseThrow(
                () -> new IOException("unsupported solver descriptor ABI: " + os + " " + arch));
    return new StoreDescriptor(
        platform, open(platform, platform.cwd, site.toRealPath(), platform.directoryFlags));
  }

  StoreDescriptor directory(Path name) throws IOException {
    return child(StoreDirectory.name(name), platform.directoryFlags);
  }

  /// Opens without waiting for a FIFO peer, then identifies a regular file through its live fd.
  StoreDescriptor entry(Path name) throws IOException {
    return child(StoreDirectory.name(name), platform.fileFlags);
  }

  /// Lists the held directory through a fresh open of its own `.`, so the names are this
  /// directory's even if its path now names another, and the listing has its own read offset. Each
  /// name but `.` and `..` goes to the action as it is read, in the kernel's order, so an action
  /// that refuses at a limit stops the listing there. Any failure, checked or not, still closes the
  /// listing.
  void list(Listing action) throws IOException {
    OpenDirectory openDirectory = Calls.OPEN_DIRECTORY.get();
    NextEntry nextEntry = Calls.NEXT_ENTRY.get();
    CloseDirectory closeDirectory = Calls.CLOSE_DIRECTORY.get();
    IntUnaryOperator close = Calls.CLOSE.get();
    int listing = open(platform, number(), SELF, platform.directoryFlags);
    try (var arena = Arena.ofConfined()) {
      var state = arena.allocate(Calls.STATE);
      MemorySegment stream = openDirectory.open(state, listing);
      if (stream.address() == 0) {
        IOException failure = failure("cannot list solver directory", state);
        if (close.applyAsInt(listing) != 0)
          failure.addSuppressed(new IOException("cannot close solver listing"));
        throw failure;
      }

      // The stream now owns the listing descriptor, and closing the stream closes both.
      boolean closed;
      try {
        entries(stream, nextEntry, arena, action);
      } finally {
        closed = closeDirectory.close(stream) == 0;
      }
      if (!closed) throw new IOException("cannot close solver listing");
    }
  }

  /// Whether the opened object is a directory, by its own status rather than its name's.
  boolean isDirectory() throws IOException {
    return status().type() == DIRECTORY;
  }

  /// Reads the opened object only once its own status shows a regular file, so a FIFO, device or
  /// directory put at the name before or after the open is never read or waited on.
  SeekableByteChannel regularChannel() throws IOException {
    if (status().type() != REGULAR) throw new IllegalArgumentException("invalid solver store");
    // The only mutable file status flag set by our O_RDONLY open is O_NONBLOCK.
    if (Calls.FCNTL.get().call(number(), F_SETFL, 0) != 0)
      throw new IOException("cannot set blocking store read");
    return new Reader();
  }

  /// The kernel's name for this descriptor, for the Linux fallback that opens children through it.
  /// Linux resolves `/proc/self/fd` within the calling process alone. Darwin's `/dev/fd` lookups
  /// can fail with a bad descriptor while another process looks up the same number, so no store
  /// read goes through an alias.
  Path alias() throws IOException {
    if (!Files.getFileStore(platform.aliases).type().equals(platform.fileSystem)) {
      throw new IOException("solver store requires the kernel descriptor filesystem");
    }
    return platform.aliases.resolve(Integer.toString(number()));
  }

  private int number() throws IOException {
    if (closed) throw new IOException("solver descriptor is closed");
    return fd;
  }

  @Override
  public void close() throws IOException {
    if (closed) return;
    closed = true;
    if (Calls.CLOSE.get().applyAsInt(fd) != 0)
      throw new IOException("cannot close solver descriptor");
  }

  private StoreDescriptor child(Path name, int flags) throws IOException {
    return new StoreDescriptor(platform, open(platform, number(), name, flags));
  }

  /// Passes every entry but `.` and `..` of an open directory stream to the action.
  private void entries(MemorySegment stream, NextEntry nextEntry, Arena arena, Listing action)
      throws IOException {
    var entry = arena.allocate(platform.abi.entryBytes, Long.BYTES);
    var next = arena.allocate(ADDRESS);
    while (true) {
      // readdir_r returns its error instead of setting errno, so the end needs no errno reset.
      int error = nextEntry.next(stream, entry, next);
      if (error != 0) throw new IOException("cannot list solver directory (errno " + error + ")");
      if (next.get(ADDRESS, 0).address() == 0) return;

      String name = entry.getString(platform.abi.entryName, StandardCharsets.UTF_8);
      if (name.equals(".") || name.equals("..")) continue;
      // Store names are ASCII. Refuse any other name here: under a POSIX locale the JDK cannot
      // even make it a Path.
      if (name.chars().anyMatch(character -> character >= 0x80))
        throw new IllegalArgumentException("invalid solver store");
      action.accept(Path.of(name));
    }
  }

  /// The opened object's file type bits and size, from fstat on this descriptor.
  private Status status() throws IOException {
    Fstat fstat = Calls.FSTAT.get();
    try (var arena = Arena.ofConfined()) {
      var state = arena.allocate(Calls.STATE);
      var buffer = arena.allocate(platform.abi.statBytes, Long.BYTES);
      if (fstat.stat(state, number(), buffer) != 0)
        throw failure("cannot inspect solver entry", state);

      // st_mode is 16 bits on Darwin and 32 on Linux; every supported ABI is little-endian, so
      // the file type bits are in the first two bytes of both.
      int mode = Short.toUnsignedInt(buffer.get(JAVA_SHORT_UNALIGNED, platform.abi.mode));
      return new Status(mode & TYPE_BITS, buffer.get(JAVA_LONG_UNALIGNED, platform.abi.size));
    }
  }

  /// Opens one name relative to a held descriptor and returns the new descriptor. Only ENOENT
  /// represents an absent ancestor. Refuse a leaf link as an invalid store entry.
  private static int open(Platform platform, int parent, Path path, int flags) throws IOException {
    Open openat = Calls.OPEN.get();
    try (var arena = Arena.ofConfined()) {
      var state = arena.allocate(Calls.STATE);
      int result = openat.open(state, parent, arena.allocateFrom(path.toString()), flags);
      if (result >= 0) return result;
      int error = state.get(JAVA_INT, Calls.ERRNO);
      if (error == ENOENT) throw new NoSuchFileException(path.toString());
      if (flags == platform.fileFlags && error == platform.loop)
        throw new IllegalArgumentException("invalid solver store");
      throw new IOException("cannot open solver entry " + path + " (errno " + error + ")");
    }
  }

  private static IOException failure(String message, MemorySegment state) {
    return new IOException(message + " (errno " + state.get(JAVA_INT, Calls.ERRNO) + ")");
  }

  /// The type bits of an opened object's mode and its size in bytes.
  private record Status(int type, long size) {}

  /// Reads the regular file this descriptor holds. Closing the channel leaves the descriptor to its
  /// owner, which closes it.
  private final class Reader implements SeekableByteChannel {
    private boolean open = true;

    /// Reads at most one bounded block into the target, returning -1 at the end of the file.
    @Override
    public int read(ByteBuffer target) throws IOException {
      if (!open) throw new ClosedChannelException();
      int wanted = Math.min(target.remaining(), MAX_READ_BYTES);
      if (wanted == 0) return 0;

      Read read = Calls.READ.get();
      try (var arena = Arena.ofConfined()) {
        var state = arena.allocate(Calls.STATE);
        var block = arena.allocate(wanted);
        long count = read.read(state, number(), block, wanted);
        if (count < 0) throw failure("cannot read solver entry", state);
        if (count == 0) return -1;
        target.put(block.asSlice(0, count).asByteBuffer());
        if (READ_BYTES.isBound()) READ_BYTES.get().accept((int) count);
        return (int) count;
      }
    }

    @Override
    public int write(ByteBuffer source) {
      throw new NonWritableChannelException();
    }

    @Override
    public long position() throws IOException {
      return seek(0, SEEK_CUR);
    }

    @Override
    public SeekableByteChannel position(long position) throws IOException {
      if (position < 0) throw new IllegalArgumentException("negative store read position");
      seek(position, SEEK_SET);
      return this;
    }

    @Override
    public long size() throws IOException {
      if (!open) throw new ClosedChannelException();
      return status().size();
    }

    @Override
    public SeekableByteChannel truncate(long size) {
      throw new NonWritableChannelException();
    }

    @Override
    public boolean isOpen() {
      return open;
    }

    @Override
    public void close() {
      open = false;
    }

    /// Moves or reports the descriptor's offset with lseek.
    private long seek(long offset, int whence) throws IOException {
      if (!open) throw new ClosedChannelException();
      Seek lseek = Calls.SEEK.get();
      try (var arena = Arena.ofConfined()) {
        var state = arena.allocate(Calls.STATE);
        long result = lseek.seek(state, number(), offset, whence);
        if (result < 0) throw failure("cannot position solver entry", state);
        return result;
      }
    }
  }

  /// Byte layouts of `struct stat` and `struct dirent` that the descriptor reads: the size of
  /// `struct stat`, the offsets of `st_mode` and `st_size`, the size of the `struct dirent` that
  /// `readdir_r` fills and the offset of `d_name`. Each value is `sizeof` or `offsetof` from the
  /// platform's own headers.
  private enum Abi {
    // Darwin's 64-bit inode structures, used by every arm64 name and x86_64's `$INODE64` names.
    DARWIN(144, 4, 96, 1048, 21),
    // The kernel's generic layout, which glibc and musl both use on arm64.
    LINUX_ARM64(128, 16, 48, 280, 19),
    LINUX_AMD64(144, 24, 48, 280, 19);

    private final int statBytes;
    private final int mode;
    private final int size;
    private final int entryBytes;
    private final int entryName;

    /// Records one ABI's sizes and offsets in bytes.
    Abi(int statBytes, int mode, int size, int entryBytes, int entryName) {
      this.statBytes = statBytes;
      this.mode = mode;
      this.size = size;
      this.entryBytes = entryBytes;
      this.entryName = entryName;
    }
  }

  /// Flags follow the platform headers: directories require O_DIRECTORY; reads require O_NONBLOCK
  /// and O_NOCTTY. Both are read-only, close-on-exec and no-follow. Never guess on another ABI.
  private enum Platform {
    DARWIN_ARM64(
        "/dev/fd",
        "devfs",
        -2,
        62,
        0x1000000 | 0x100,
        0x100000,
        0x4 | 0x20000,
        Abi.DARWIN,
        "",
        OptionalInt.empty()),
    DARWIN_X86_64(
        "/dev/fd",
        "devfs",
        -2,
        62,
        0x1000000 | 0x100,
        0x100000,
        0x4 | 0x20000,
        Abi.DARWIN,
        "$INODE64",
        OptionalInt.empty()),
    LINUX_ARM64(
        "/proc/self/fd",
        "proc",
        -100,
        40,
        0x80000 | 0x8000,
        0x4000,
        0x800 | 0x100,
        Abi.LINUX_ARM64,
        "",
        OptionalInt.of(0)),
    LINUX_AMD64(
        "/proc/self/fd",
        "proc",
        -100,
        40,
        0x80000 | 0x20000,
        0x10000,
        0x800 | 0x100,
        Abi.LINUX_AMD64,
        "",
        OptionalInt.of(1));

    private final Path aliases;
    private final String fileSystem;
    private final int cwd;
    private final int loop;
    private final int directoryFlags;
    private final int fileFlags;
    private final Abi abi;
    private final String inodeSymbols;
    private final OptionalInt statVersion;

    /// Shares no-follow and close-on-exec between the directory and regular-file open flags.
    /// `inodeSymbols` suffixes the libc names whose structures carry an inode number. `statVersion`
    /// is the `_STAT_VER` that glibc's `__fxstat` takes for this layout, where glibc before 2.33
    /// exports no `fstat`.
    Platform(
        String aliases,
        String fileSystem,
        int cwd,
        int loop,
        int common,
        int directory,
        int file,
        Abi abi,
        String inodeSymbols,
        OptionalInt statVersion) {
      this.aliases = Path.of(aliases);
      this.fileSystem = fileSystem;
      this.cwd = cwd;
      this.loop = loop;
      directoryFlags = common | directory;
      fileFlags = common | file;
      this.abi = abi;
      this.inodeSymbols = inodeSymbols;
      this.statVersion = statVersion;
    }

    /// Selects only platforms with known flags and structure layouts.
    private static Optional<Platform> host() {
      String os = System.getProperty("os.name");
      String arch = System.getProperty("os.arch");
      return switch (os + "/" + arch) {
        case "Linux/aarch64" -> Optional.of(LINUX_ARM64);
        case "Linux/amd64", "Linux/x86_64" -> Optional.of(LINUX_AMD64);
        case "Mac OS X/aarch64" -> Optional.of(DARWIN_ARM64);
        case "Mac OS X/x86_64", "Mac OS X/amd64" -> Optional.of(DARWIN_X86_64);
        default -> Optional.empty();
      };
    }
  }

  /// Signature of openat with errno captured by the linker at return.
  public interface Open {
    /// Opens one entry relative to a descriptor.
    int open(MemorySegment state, int parent, MemorySegment path, int flags);
  }

  /// Signature of fcntl for commands taking one variadic int.
  public interface Fcntl {
    /// Changes only the file status flags of the owned descriptor.
    int call(int fd, int command, int flags);
  }

  /// Receives each name a listing reads.
  @FunctionalInterface
  interface Listing {
    /// Handles one entry of the listed directory while the listing is open.
    void accept(Path name) throws IOException;
  }

  /// Signature of fstat with errno captured by the linker at return.
  public interface Fstat {
    /// Fills a `struct stat` for the descriptor.
    int stat(MemorySegment state, int fd, MemorySegment buffer);
  }

  /// Signature of glibc's `__fxstat` with errno captured by the linker at return.
  public interface VersionedFstat {
    /// Fills the `struct stat` of the given layout version for the descriptor.
    int stat(MemorySegment state, int version, int fd, MemorySegment buffer);
  }

  /// Signature of read with errno captured by the linker at return.
  public interface Read {
    /// Reads at most `count` bytes at the descriptor's offset.
    long read(MemorySegment state, int fd, MemorySegment buffer, long count);
  }

  /// Signature of lseek with errno captured by the linker at return.
  public interface Seek {
    /// Moves the descriptor's offset.
    long seek(MemorySegment state, int fd, long offset, int whence);
  }

  /// Signature of fdopendir with errno captured by the linker at return.
  public interface OpenDirectory {
    /// Takes ownership of a directory descriptor as a stream, or returns NULL.
    MemorySegment open(MemorySegment state, int fd);
  }

  /// Signature of readdir_r, which returns an error number.
  public interface NextEntry {
    /// Fills the entry and points `next` at it, or sets `next` to NULL at the end.
    int next(MemorySegment stream, MemorySegment entry, MemorySegment next);
  }

  /// Signature of closedir.
  public interface CloseDirectory {
    /// Closes the stream and the descriptor it owns.
    int close(MemorySegment stream);
  }

  /// One libc function, bound once when the calls are first used, or why it could not be. A store
  /// read that needs a missing function fails with an IOException, which the worker reports as its
  /// store refusal; the other functions stay usable.
  record Linked<T>(Optional<T> function, String reason) {
    /// Returns the bound function, or fails naming what is missing.
    T get() throws IOException {
      return function.orElseThrow(() -> new IOException("solver store cannot use libc: " + reason));
    }

    /// A function bound from this one, or this one's reason when it is missing.
    <U> Linked<U> map(Function<T, U> adapter) {
      return new Linked<>(function.map(adapter), reason);
    }

    /// Records a function that could not be bound.
    static <T> Linked<T> missing(String reason) {
      return new Linked<>(Optional.empty(), reason);
    }
  }

  /// The POSIX calls that open, inspect, list and read through held descriptors.
  static final class Calls {
    private static final MemoryLayout STATE = Linker.Option.captureStateLayout();
    private static final long ERRNO =
        STATE.byteOffset(MemoryLayout.PathElement.groupElement("errno"));
    private static final Linker.Option ERRNO_AT_RETURN = Linker.Option.captureCallState("errno");
    private static final String INODE_SYMBOLS =
        Platform.host().map(platform -> platform.inodeSymbols).orElse("");
    private static final Linked<Open> OPEN =
        bind(
            Open.class,
            "openat",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
            Linker.Option.firstVariadicArg(3),
            ERRNO_AT_RETURN);
    private static final Linked<Fcntl> FCNTL =
        bind(
            Fcntl.class,
            "fcntl",
            FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
            Linker.Option.firstVariadicArg(2));
    private static final Linked<IntUnaryOperator> CLOSE =
        bind(IntUnaryOperator.class, "close", FunctionDescriptor.of(JAVA_INT, JAVA_INT));
    private static final Linked<Fstat> FSTAT = fstat();
    private static final Linked<Read> READ =
        bind(
            Read.class,
            "read",
            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
            ERRNO_AT_RETURN);
    private static final Linked<Seek> SEEK =
        bind(
            Seek.class,
            "lseek",
            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT),
            ERRNO_AT_RETURN);
    private static final Linked<OpenDirectory> OPEN_DIRECTORY =
        bind(
            OpenDirectory.class,
            "fdopendir" + INODE_SYMBOLS,
            FunctionDescriptor.of(ADDRESS, JAVA_INT),
            ERRNO_AT_RETURN);
    private static final Linked<NextEntry> NEXT_ENTRY =
        bind(
            NextEntry.class,
            "readdir_r" + INODE_SYMBOLS,
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
    private static final Linked<CloseDirectory> CLOSE_DIRECTORY =
        bind(CloseDirectory.class, "closedir", FunctionDescriptor.of(JAVA_INT, ADDRESS));

    /// Binds fstat. glibc before 2.33 exports it only as `__fxstat`, which takes the structure
    /// layout version first, so on Linux that version is passed through instead.
    private static Linked<Fstat> fstat() {
      Linked<Fstat> direct =
          bind(
              Fstat.class,
              "fstat" + INODE_SYMBOLS,
              FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS),
              ERRNO_AT_RETURN);
      OptionalInt version =
          Platform.host().map(platform -> platform.statVersion).orElse(OptionalInt.empty());
      if (direct.function().isPresent() || version.isEmpty()) return direct;

      int layout = version.getAsInt();
      Linked<Fstat> versioned =
          bind(
                  VersionedFstat.class,
                  "__fxstat",
                  FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
                  ERRNO_AT_RETURN)
              .<Fstat>map(call -> (state, fd, buffer) -> call.stat(state, layout, fd, buffer));
      if (versioned.function().isPresent()) return versioned;
      return Linked.missing(direct.reason() + " and " + versioned.reason());
    }

    /// Adapts a libc symbol to a typed interface with the platform linker's variadic calling
    /// convention. A missing symbol, or a linker that refuses it, leaves only this function
    /// unusable.
    @SuppressWarnings("restricted") // Each POSIX function is bound to its exact C signature above.
    static <T> Linked<T> bind(
        Class<T> type, String name, FunctionDescriptor signature, Linker.Option... options) {
      try {
        Linker linker = Linker.nativeLinker();
        Optional<MemorySegment> symbol = linker.defaultLookup().find(name);
        if (symbol.isEmpty()) return Linked.missing("no " + name);
        T function =
            MethodHandleProxies.asInterfaceInstance(
                type, linker.downcallHandle(symbol.get(), signature, options));
        return new Linked<>(Optional.of(function), "");
      } catch (UnsupportedOperationException
          | IllegalArgumentException
          | IllegalCallerException e) {
        // No native linker here, a signature it cannot call, or native access denied.
        return Linked.missing("cannot bind " + name + " (" + e.getMessage() + ")");
      }
    }

    private Calls() {}
  }
}
