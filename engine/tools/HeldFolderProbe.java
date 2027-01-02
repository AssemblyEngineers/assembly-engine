import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/// Shows on a real Windows what an open folder handle that does not share deletion prevents, and
/// whether a folder can be flushed through one. It prints facts and judges nothing.
///
/// Run with `java --enable-native-access=ALL-UNNAMED HeldFolderProbe.java <empty folder>`.
public final class HeldFolderProbe {
  private static final int LIST = 0x1;
  private static final int READ_ATTRIBUTES = 0x80;
  private static final int GENERIC_WRITE = 0x40000000;
  private static final int SHARE_READ_WRITE = 0x3;
  private static final int SHARE_ALL = 0x7;
  private static final int OPEN_EXISTING = 3;
  // Opens a folder, and a link itself rather than what it leads to.
  private static final int FOLDER_NOT_LINK = 0x02000000 | 0x00200000;
  private static final int FILE_ID_INFO = 18;
  private static final int ATTRIBUTE_TAG_INFO = 9;

  private static final Linker LINKER = Linker.nativeLinker();
  private static final Arena ARENA = Arena.global();
  private static final SymbolLookup KERNEL = SymbolLookup.libraryLookup("kernel32", ARENA);
  private static final MemoryLayout STATE = Linker.Option.captureStateLayout();
  private static final MemorySegment LAST = ARENA.allocate(STATE);

  private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
  private static final MethodHandle CREATE =
      bind(
          "CreateFileW",
          FunctionDescriptor.of(
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              INT,
              INT,
              ValueLayout.ADDRESS,
              INT,
              INT,
              ValueLayout.ADDRESS));
  private static final MethodHandle FLUSH =
      bind("FlushFileBuffers", FunctionDescriptor.of(INT, ValueLayout.ADDRESS));
  private static final MethodHandle CLOSE =
      bind("CloseHandle", FunctionDescriptor.of(INT, ValueLayout.ADDRESS));
  private static final MethodHandle BASIC =
      bind(
          "GetFileInformationByHandle",
          FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
  private static final MethodHandle INFO =
      bind(
          "GetFileInformationByHandleEx",
          FunctionDescriptor.of(INT, ValueLayout.ADDRESS, INT, ValueLayout.ADDRESS, INT));

  private static final MethodHandle CONTROL =
      bind(
          "DeviceIoControl",
          FunctionDescriptor.of(
              INT,
              ValueLayout.ADDRESS,
              INT,
              ValueLayout.ADDRESS,
              INT,
              ValueLayout.ADDRESS,
              INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS));

  private interface Step {
    void run() throws Throwable;
  }

  private HeldFolderProbe() {}

  private static MethodHandle bind(String name, FunctionDescriptor shape) {
    return LINKER.downcallHandle(
        KERNEL.find(name).orElseThrow(), shape, Linker.Option.captureCallState("GetLastError"));
  }

  private static int lastError() {
    return LAST.get(INT, STATE.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError")));
  }

  private static MemorySegment open(Path path, int access, int share) throws Throwable {
    MemorySegment name = ARENA.allocateFrom(path.toString(), StandardCharsets.UTF_16LE);
    var handle =
        (MemorySegment)
            CREATE.invokeExact(
                LAST,
                name,
                access,
                share,
                MemorySegment.NULL,
                OPEN_EXISTING,
                FOLDER_NOT_LINK,
                MemorySegment.NULL);
    if (handle.address() == -1) throw new IOException("open failed with " + lastError());
    return handle;
  }

  private static void close(MemorySegment handle) throws Throwable {
    int closed = (int) CLOSE.invokeExact(LAST, handle);
    if (closed == 0) throw new IOException("close failed with " + lastError());
  }

  private static void flush(MemorySegment handle) throws Throwable {
    int flushed = (int) FLUSH.invokeExact(LAST, handle);
    if (flushed == 0) throw new IOException("flush failed with " + lastError());
  }

  private static MemorySegment info(MemorySegment handle, int kind, int size) throws Throwable {
    MemorySegment answer = ARENA.allocate(size, 8);
    int read = (int) INFO.invokeExact(LAST, handle, kind, answer, size);
    if (read == 0) throw new IOException("information failed with " + lastError());
    return answer;
  }

  /// The volume and the 128 bits that name a file on it.
  private static String identity(Path path) throws Throwable {
    MemorySegment handle = open(path, READ_ATTRIBUTES, SHARE_ALL);
    try {
      MemorySegment id = info(handle, FILE_ID_INFO, 24);
      return "%x:%016x%016x"
          .formatted(
              id.get(ValueLayout.JAVA_LONG, 0),
              id.get(ValueLayout.JAVA_LONG, 16),
              id.get(ValueLayout.JAVA_LONG, 8));
    } finally {
      close(handle);
    }
  }

  /// Turns an existing folder into a junction, as another program with the right to write could.
  private static void turnIntoJunction(Path folder, Path target) throws Throwable {
    turnIntoJunction(folder, target, GENERIC_WRITE);
  }

  private static void turnIntoJunction(Path folder, Path target, int access) throws Throwable {
    byte[] name = ("\\??\\" + target).getBytes(StandardCharsets.UTF_16LE);
    byte[] shown = target.toString().getBytes(StandardCharsets.UTF_16LE);
    int paths = name.length + 2 + shown.length + 2;
    MemorySegment data = ARENA.allocate(16 + paths, 8);
    ValueLayout.OfShort number = ValueLayout.JAVA_SHORT;
    data.set(INT, 0, 0xA0000003);
    data.set(number, 4, (short) (8 + paths));
    data.set(number, 10, (short) name.length);
    data.set(number, 12, (short) (name.length + 2));
    data.set(number, 14, (short) shown.length);
    MemorySegment.copy(name, 0, data, ValueLayout.JAVA_BYTE, 16, name.length);
    MemorySegment.copy(shown, 0, data, ValueLayout.JAVA_BYTE, 16 + name.length + 2, shown.length);
    MemorySegment writer = open(folder, access, SHARE_ALL);
    try {
      int set =
          (int)
              CONTROL.invokeExact(
                  LAST,
                  writer,
                  0x000900A4,
                  data,
                  (int) data.byteSize(),
                  MemorySegment.NULL,
                  0,
                  ARENA.allocate(8),
                  MemorySegment.NULL);
      if (set == 0) throw new IOException("setting the link failed with " + lastError());
    } finally {
      close(writer);
    }
  }

  private static boolean isLink(MemorySegment handle) throws Throwable {
    MemorySegment answer = ARENA.allocate(52, 8);
    int read = (int) BASIC.invokeExact(LAST, handle, answer);
    if (read == 0) throw new IOException("attributes failed with " + lastError());
    System.out.println("  attributes by the older call: " + answer.get(INT, 0));
    if ((answer.get(INT, 0) & 0x400) == 0) return false;
    return (info(handle, ATTRIBUTE_TAG_INFO, 8).get(INT, 0) & 0x400) != 0;
  }

  /// Tries to turn folders into junctions while they are held in different ways.
  private static void junctions(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== turning a folder into a junction");
    Path free = Files.createDirectory(parent.resolve("free"));
    show("an empty folder nobody holds", () -> turnIntoJunction(free, elsewhere));
    show(
        "  a file created through it lands elsewhere",
        () -> {
          Files.writeString(free.resolve("x.json"), "x");
          Files.delete(elsewhere.resolve("x.json"));
        });

    Path empty = Files.createDirectory(parent.resolve("empty"));
    MemorySegment shared = open(empty, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    show("an empty folder held with read and write sharing", () -> turnIntoJunction(empty, elsewhere));
    System.out.println("  the held handle says it is a link: " + isLink(shared));
    close(shared);

    Path full = Files.createDirectory(parent.resolve("full"));
    Path child = Files.createDirectory(full.resolve("child"));
    MemorySegment outer = open(full, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    show("a folder with a child, held the same way", () -> turnIntoJunction(full, elsewhere));
    MemorySegment inner = open(child, LIST | READ_ATTRIBUTES, 0x1);
    show("its empty child, held with read sharing", () -> turnIntoJunction(child, elsewhere));
    show("  a file in the child", () -> Files.writeString(child.resolve("a.json"), "a"));
    show("  list the child", () -> Files.list(child).close());
    show("  delete the file", () -> Files.delete(child.resolve("a.json")));
    show("  delete the child", () -> Files.delete(child));
    close(inner);

    MemorySegment writing = open(child, LIST | READ_ATTRIBUTES | GENERIC_WRITE, 0x1);
    show("the child, held for writing with read sharing", () -> turnIntoJunction(child, elsewhere));
    show("  flush through the held handle", () -> flush(writing));
    show("  a file in the child", () -> Files.writeString(child.resolve("a.json"), "a"));
    show("  list the child", () -> Files.list(child).close());
    close(writing);
    close(outer);
  }

  /// The right to write attributes alone may be enough to set a link, past any sharing.
  private static void attributesOnly(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== a program with only the right to write attributes");
    Path free = Files.createDirectory(parent.resolve("attributes-free"));
    show("junction on a folder nobody holds", () -> turnIntoJunction(free, elsewhere, 0x100));

    Path strict = Files.createDirectory(parent.resolve("attributes-strict"));
    MemorySegment reading = open(strict, LIST | READ_ATTRIBUTES, 0x1);
    System.out.println("  a link before: " + isLink(reading));
    show("junction on an empty folder held with read sharing", () -> turnIntoJunction(strict, elsewhere, 0x100));
    System.out.println("  the held handle now says link: " + isLink(reading));
    Path strictFile = strict.resolve("kept");
    show("  a kept file created by path", () -> Files.writeString(strictFile, ""));
    System.out.println("  it landed elsewhere: " + Files.exists(elsewhere.resolve("kept")));
    Files.deleteIfExists(elsewhere.resolve("kept"));
    close(reading);

    Path none = Files.createDirectory(parent.resolve("attributes-none"));
    MemorySegment alone = open(none, LIST | READ_ATTRIBUTES, 0);
    show("junction on an empty folder held without sharing", () -> turnIntoJunction(none, elsewhere, 0x100));
    close(alone);

    Path kept = Files.createDirectory(parent.resolve("attributes-kept"));
    Path keeper = Files.writeString(kept.resolve("serve-1"), "");
    MemorySegment wide = open(kept, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    MemorySegment file = open(keeper, READ_ATTRIBUTES | LIST, SHARE_READ_WRITE);
    show("junction on a folder with a kept file", () -> turnIntoJunction(kept, elsewhere, 0x100));
    System.out.println("  the held handle says link: " + isLink(wide));
    close(file);
    close(wide);
  }

  private static final MethodHandle CREATE_BELOW =
      LINKER.downcallHandle(
          SymbolLookup.libraryLookup("ntdll", ARENA).find("NtCreateFile").orElseThrow(),
          FunctionDescriptor.of(
              INT,
              ValueLayout.ADDRESS,
              INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              INT,
              INT,
              INT,
              INT,
              ValueLayout.ADDRESS,
              INT));

  /// Opens (1) or creates (2) a name relative to an open folder, without following a link.
  private static MemorySegment below(MemorySegment folder, String name, int disposition, int kind)
      throws Throwable {
    byte[] letters = name.getBytes(StandardCharsets.UTF_16LE);
    MemorySegment buffer = ARENA.allocate(letters.length, 2);
    MemorySegment.copy(letters, 0, buffer, ValueLayout.JAVA_BYTE, 0, letters.length);
    MemorySegment text = ARENA.allocate(16, 8);
    text.set(ValueLayout.JAVA_SHORT, 0, (short) letters.length);
    text.set(ValueLayout.JAVA_SHORT, 2, (short) letters.length);
    text.set(ValueLayout.ADDRESS, 8, buffer);
    MemorySegment object = ARENA.allocate(48, 8);
    object.set(INT, 0, 48);
    object.set(ValueLayout.ADDRESS, 8, folder);
    object.set(ValueLayout.ADDRESS, 16, text);
    MemorySegment opened = ARENA.allocate(ValueLayout.ADDRESS);
    int status =
        (int)
            CREATE_BELOW.invokeExact(
                opened,
                0x00100000 | LIST | READ_ATTRIBUTES,
                object,
                ARENA.allocate(16, 8),
                MemorySegment.NULL,
                0x80,
                SHARE_READ_WRITE,
                disposition,
                0x00200000 | 0x20 | kind,
                MemorySegment.NULL,
                0);
    if (status != 0) throw new IOException("status " + Integer.toHexString(status));
    return opened.get(ValueLayout.ADDRESS, 0);
  }

  /// Creates the kept file and opens the next folder by the open handle instead of by path.
  private static void relative(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== names relative to the open folder");
    Path plain = Files.createDirectory(parent.resolve("relative-plain"));
    MemorySegment held = open(plain, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    MemorySegment file = below(held, "kept", 2, 0x40);
    System.out.println("  created in the folder: " + Files.exists(plain.resolve("kept")));
    show("delete the kept file", () -> Files.delete(plain.resolve("kept")));
    show("junction now", () -> turnIntoJunction(plain, elsewhere, 0x100));
    close(file);
    close(held);

    Path swapped = Files.createDirectory(parent.resolve("relative-swapped"));
    Path other = Files.createDirectory(elsewhere.resolve("next"));
    MemorySegment before = open(swapped, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    show("junction before the kept file", () -> turnIntoJunction(swapped, elsewhere, 0x100));
    show("  create the kept file", () -> close(below(before, "kept", 2, 0x40)));
    System.out.println("  it landed elsewhere: " + Files.exists(elsewhere.resolve("kept")));
    show("  open the next folder", () -> close(below(before, "next", 1, 0x1)));
    System.out.println("  asked again, it is a link: " + isLink(before));
    close(before);
    Files.deleteIfExists(elsewhere.resolve("kept"));
    Files.delete(other);
  }

  /// A folder above is not protected until the next one is held.
  private static void wayDown(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== a folder above, emptied before the next one is held");
    Path store = Files.createDirectory(parent.resolve("store"));
    Path jobs = Files.createDirectory(store.resolve("jobs"));
    Path other = Files.createDirectory(elsewhere.resolve("jobs"));
    MemorySegment above = open(store, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    System.out.println("  the one above is a link: " + isLink(above));
    show("move the next one away", () -> Files.move(jobs, parent.resolve("away")));
    show("turn the one above into a junction", () -> turnIntoJunction(store, elsewhere));
    MemorySegment next = open(jobs, LIST | READ_ATTRIBUTES, 0x1);
    System.out.println("  the next one is a link: " + isLink(next));
    show("  the next one is the folder elsewhere", () -> {
      close(next);
      System.out.println("  " + identity(jobs).equals(identity(other)));
    });
    System.out.println("  asked again, the one above is a link: " + isLink(above));
    close(above);
    Files.delete(other);
  }

  private static void show(String what, Step step) {
    try {
      step.run();
      System.out.println("works    " + what);
    } catch (Throwable failure) {
      System.out.println("refused  " + what + " (" + failure + ")");
    }
  }

  private static void command(String... words) throws Throwable {
    Process process = new ProcessBuilder(words).redirectErrorStream(true).start();
    String said = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (process.waitFor() != 0) throw new IOException(said.strip());
  }

  /// Two commands and the program one of them started, all in one folder held with read sharing.
  private static void together(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== two holders with read access and read sharing");
    Path folder = Files.createDirectory(parent.resolve("together"));
    MemorySegment above = open(parent, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    MemorySegment first = open(folder, LIST | READ_ATTRIBUTES, 0x1);
    try {
      show(
          "a second holder with read sharing",
          () -> {
            MemorySegment second = open(folder, LIST | READ_ATTRIBUTES, 0x1);
            try {
              show("  turn the empty folder into a junction", () -> turnIntoJunction(folder, elsewhere));
              show("  rename it", () -> Files.move(folder, parent.resolve("gone")));
            } finally {
              close(second);
            }
          });
      show(
          "a second holder that shares reading and writing",
          () -> close(open(folder, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE)));
      show(
          "a second holder with write access, as a flush needs",
          () -> close(open(folder, LIST | GENERIC_WRITE, SHARE_ALL)));
      String file = folder.resolve("a.json").toString();
      String next = folder.resolve("b.json").toString();
      show("another process creates a file", () -> command("cmd", "/c", "echo a>" + file));
      show("another process creates a second", () -> command("cmd", "/c", "echo b>" + next));
      show("another process replaces the first", () -> command("cmd", "/c", "move", "/y", next, file));
      show("  which now holds: " + Files.readString(Path.of(file)).strip(), () -> {});
      show("another process deletes it", () -> command("cmd", "/c", "del", file));
      System.out.println("  it is gone: " + Files.notExists(Path.of(file)));
      show(
          "another process starts in the folder",
          () -> {
            Process process =
                new ProcessBuilder("cmd", "/c", "echo c>c.json").directory(folder.toFile()).start();
            if (process.waitFor() != 0) throw new IOException("status " + process.exitValue());
            Files.delete(folder.resolve("c.json"));
          });
    } finally {
      close(first);
      close(above);
    }
  }

  /// Replaces a file while the folder is shared for reading only, then hands over to a kept file.
  private static void handedOver(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== from reading only to a kept file without a gap");
    Path folder = Files.createDirectory(parent.resolve("handed"));
    Path old = folder.resolve("a.json");
    Path next = folder.resolve("b.json");
    MemorySegment strict = open(folder, LIST | READ_ATTRIBUTES, 0x1);
    System.out.println("  it is a link: " + isLink(strict));
    Files.writeString(old, "a");
    Files.writeString(next, "b");
    show(
        "this process replaces a file under reading only",
        () ->
            Files.move(
                next, old, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    Files.deleteIfExists(next);
    Files.deleteIfExists(old);
    Path keeper = Files.writeString(folder.resolve("serve-1"), "");
    MemorySegment file = open(keeper, READ_ATTRIBUTES | LIST, SHARE_READ_WRITE);
    MemorySegment shared = open(folder, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    close(strict);
    try {
      show("turn the folder into a junction", () -> turnIntoJunction(folder, elsewhere));
      Files.writeString(old, "a");
      Files.writeString(next, "b");
      show(
          "another process replaces a file",
          () -> command("cmd", "/c", "move", "/y", next.toString(), old.toString()));
      System.out.println("  which now holds: " + Files.readString(old));
      show("another process deletes the kept file", () -> command("cmd", "/c", "del", keeper.toString()));
      System.out.println("  it is still there: " + Files.exists(keeper));
      show(
          "a second command takes the same steps",
          () -> {
            MemorySegment second = open(folder, LIST | READ_ATTRIBUTES, 0x1);
            Path own = Files.writeString(folder.resolve("serve-2"), "");
            MemorySegment ownFile = open(own, READ_ATTRIBUTES | LIST, SHARE_READ_WRITE);
            MemorySegment wide = open(folder, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
            close(second);
            close(ownFile);
            close(wide);
            Files.delete(own);
          });
    } finally {
      close(file);
      close(shared);
    }
  }

  /// Keeps the folder from becoming empty instead of sharing it for reading only.
  private static void kept(Path parent, Path elsewhere) throws Throwable {
    System.out.println("== a folder shared for reading and writing, with a kept file in it");
    Path folder = Files.createDirectory(parent.resolve("kept"));
    Path keeper = Files.writeString(folder.resolve("serve-1"), "");
    MemorySegment above = open(folder, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    MemorySegment file = open(keeper, READ_ATTRIBUTES | LIST, SHARE_READ_WRITE);
    try {
      show("delete the kept file", () -> Files.delete(keeper));
      show("rename the kept file", () -> Files.move(keeper, folder.resolve("other")));
      show("rename the kept file away", () -> Files.move(keeper, parent.resolve("other")));
      show("turn the folder into a junction", () -> turnIntoJunction(folder, elsewhere));
      show("rename the folder", () -> Files.move(folder, parent.resolve("gone")));
      show("write to the kept file", () -> Files.writeString(keeper, "x"));
      Path old = Files.writeString(folder.resolve("a.json"), "a");
      Path next = Files.writeString(folder.resolve("b.json"), "b");
      show(
          "replace a file with an atomic rename",
          () ->
              Files.move(
                  next, old, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
      show("delete that file", () -> Files.delete(old));
      show(
          "a flush through a second handle",
          () -> {
            MemorySegment writer = open(folder, GENERIC_WRITE, SHARE_ALL);
            try {
              flush(writer);
            } finally {
              close(writer);
            }
          });
    } finally {
      close(file);
      close(above);
    }
  }

  /// Takes an empty folder on the disk to try and one on another disk that links may lead to.
  public static void main(String[] arguments) throws Throwable {
    Path root = Path.of(arguments[0]);
    Path elsewhere = Path.of(arguments[1]);
    System.out.println("file system: " + Files.getFileStore(root).type() + " at " + root);
    show("two holders", () -> together(root, elsewhere));
    show("a kept file", () -> kept(root, elsewhere));
    show("handing over", () -> handedOver(root, elsewhere));
    show("junctions", () -> junctions(Files.createDirectory(root.resolve("links")), elsewhere));
    Path more = Files.createDirectory(root.resolve("more"));
    show("attributes only", () -> attributesOnly(more, elsewhere));
    show("the way down", () -> wayDown(more, elsewhere));
    show("relative names", () -> relative(more, elsewhere));
    show("folders", () -> folders(root));
  }

  private static void folders(Path root) throws Throwable {
    Path world = Files.createDirectory(root.resolve("world"));
    Path store = Files.createDirectory(world.resolve("store"));
    Path jobs = Files.createDirectory(store.resolve("jobs"));
    Path job = Files.createDirectory(jobs.resolve("one"));
    Files.writeString(job.resolve("a.json"), "a");

    show(
        "tell folders apart",
        () -> {
          String before = identity(job);
          Path moved = Files.move(job, jobs.resolve("moved"));
          String after = identity(moved);
          Files.move(moved, job);
          Files.createDirectory(jobs.resolve("other"));
          System.out.println("  identity stays after a rename: " + before.equals(after));
          System.out.println("  another differs: " + !before.equals(identity(jobs.resolve("other"))));
        });

    System.out.println("== one folder is held");
    MemorySegment held = open(job, LIST | READ_ATTRIBUTES, SHARE_READ_WRITE);
    show("rename the held folder", () -> Files.move(job, jobs.resolve("gone")));
    show(
        "rename the held folder from another process",
        () -> command("cmd", "/c", "move", job.toString(), jobs.resolve("gone").toString()));
    show("rename the parent", () -> Files.move(jobs, store.resolve("gone")));
    show("rename a folder two above", () -> Files.move(store, world.resolve("gone")));
    show("rename the world", () -> Files.move(world, root.resolve("gone")));
    show("list the held folder", () -> Files.list(job).close());
    show("create a file", () -> Files.writeString(job.resolve("b.json"), "b"));
    show("create a folder", () -> Files.createDirectory(job.resolve("store")));
    show(
        "replace a file with an atomic rename",
        () ->
            Files.move(
                job.resolve("b.json"),
                job.resolve("a.json"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING));
    show("delete a folder inside", () -> Files.delete(job.resolve("store")));
    show("delete the last file", () -> Files.delete(job.resolve("a.json")));
    show("delete the held folder, now empty", () -> Files.delete(job));
    show("open the held folder a second time", () -> close(open(job, LIST, SHARE_READ_WRITE)));
    close(held);

    System.out.println("== an unheld folder");
    show("rename it", () -> Files.move(job, jobs.resolve("gone")));
    show("rename it back", () -> Files.move(jobs.resolve("gone"), job));

    System.out.println("== somebody else has the folder open for deletion");
    MemorySegment other = open(job, 0x00010000, SHARE_ALL);
    show("hold it", () -> close(open(job, LIST, SHARE_READ_WRITE)));
    close(other);

    System.out.println("== links");
    Path junction = jobs.resolve("junction");
    show(
        "make a junction",
        () -> command("cmd", "/c", "mklink", "/J", junction.toString(), job.toString()));
    show(
        "tell a junction from a folder",
        () -> {
          MemorySegment link = open(junction, READ_ATTRIBUTES, SHARE_READ_WRITE);
          int attributes = info(link, ATTRIBUTE_TAG_INFO, 8).get(INT, 0);
          close(link);
          System.out.println("  the handle says it is a link: " + ((attributes & 0x400) != 0));
          System.out.println("  Java says isSymbolicLink: " + Files.isSymbolicLink(junction));
        });
    show(
        "turn a held empty folder into a junction",
        () -> {
          // A link can be set on an empty folder without deleting it.
          MemorySegment folder = open(job, LIST, SHARE_READ_WRITE);
          try {
            MemorySegment writer = open(job, GENERIC_WRITE, SHARE_ALL);
            close(writer);
            System.out.println("  another program can open the held folder for writing");
          } finally {
            close(folder);
          }
        });
    show(
        "the same while the holder shares only reading",
        () -> {
          MemorySegment folder = open(job, LIST, 0x1);
          try {
            show("  create a file then", () -> Files.writeString(job.resolve("c.json"), "c"));
            show("  open it for writing then", () -> close(open(job, GENERIC_WRITE, SHARE_ALL)));
          } finally {
            close(folder);
          }
        });

    System.out.println("== flushing a folder");
    show(
        "flush with write access",
        () -> {
          MemorySegment folder = open(job, GENERIC_WRITE, SHARE_ALL);
          try {
            flush(folder);
          } finally {
            close(folder);
          }
        });
    show(
        "flush with read access",
        () -> {
          MemorySegment folder = open(job, LIST, SHARE_ALL);
          try {
            flush(folder);
          } finally {
            close(folder);
          }
        });
  }
}
