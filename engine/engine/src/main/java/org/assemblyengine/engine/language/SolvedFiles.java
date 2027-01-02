package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;

/// The reserved solved-file namespace. Inventory includes unsafe entries but never follows them.
public final class SolvedFiles {
  private static final String RESERVED = "data/solved";

  private SolvedFiles() {}

  /// The no-follow type observed when the reserved path was enumerated.
  public record Entry(String path, boolean regular, String requiredSpelling) {
    /// Explains a misspelled boundary using the name the directory actually listed.
    org.assemblyengine.engine.core.Finding spellingFinding() {
      return new org.assemblyengine.engine.core.Finding.Named(
          org.assemblyengine.engine.core.Code.RESERVED_PATH_SPELLING,
          org.assemblyengine.engine.core.Cause.NOT_ACCEPTED,
          new org.assemblyengine.engine.core.Place.WholeFile(Language.SITE_FILE),
          path + " must be spelled " + requiredSpelling);
    }
  }

  /// Lists entries relative to the site in code point order, preserving each library's ownership.
  public static List<Entry> list(Path site, List<String> libraries) throws EngineIoException {
    return capture(site, libraries).solved();
  }

  /// The directory observations held across a preflight and its later data reads.
  public static final class Inventory {
    private final List<Entry> entries;
    private final java.util.Map<String, ReservedRead> reads;

    private Inventory(List<Entry> entries, java.util.Map<String, ReservedRead> reads) {
      this.entries = entries;
      this.reads = reads;
    }

    /// The entries and safety decisions at the first observation.
    public List<Entry> entries() {
      return entries;
    }

    /// Returns no bytes if the listed file or an ancestor changed during the read.
    public java.util.Optional<byte[]> read(String path) {
      var observed = reads.get(path);
      if (observed == null) return java.util.Optional.empty();
      try {
        return java.util.Optional.of(observed.read(_ -> {}, Files::newInputStream));
      } catch (IOException unsafe) {
        return java.util.Optional.empty();
      }
    }
  }

  /// Observes entries in code point order without reading designs or file contents.
  public static Inventory observe(Path site, List<String> libraries) throws EngineIoException {
    return observe(site, site, libraries, ReservedRead::prepare);
  }

  /// Read the local reserved directory and the locked library directories independently.
  public static Inventory observe(WorldView layout, List<String> libraries)
      throws EngineIoException {
    return observe(layout.assemblyRoot(), layout.root(), libraries, ReservedRead::prepare);
  }

  /// Observes the current entry, independently of the directory walker's earlier type.
  @FunctionalInterface
  interface Preparation {
    /// Retains the current identity before any bytes are read.
    ReservedRead observe(Path root, Path file) throws IOException;
  }

  /// Collects one pass used by both binding and replay, with an explicit listing-to-observation
  /// seam.
  static Inventory observe(Path site, List<String> libraries, Preparation prepare)
      throws EngineIoException {
    return observe(site, site, libraries, prepare);
  }

  /// Retain the original local data keys while opening files beneath their actual roots.
  private static Inventory observe(
      Path assembly, Path root, List<String> libraries, Preparation prepare)
      throws EngineIoException {
    var reads = new java.util.LinkedHashMap<String, ReservedRead>();
    var entries = new ArrayList<Entry>();
    collect(assembly, "", entries, reads, prepare);
    for (String library : libraries) {
      collect(root.resolve(library), library + "/", entries, reads, prepare);
    }
    entries.sort(java.util.Comparator.comparing(Entry::path, CodePointOrder.INSTANCE));
    return new Inventory(List.copyOf(entries), reads);
  }

  /// Locate the first entry inside a locked library, or the start of a local path.
  static int libraryStart(String path) {
    String libraries =
        path.startsWith(".ae-world/libraries/") ? ".ae-world/libraries/" : SiteDirectory.LIBRARIES;
    return path.startsWith(libraries) ? path.indexOf('/', libraries.length()) + 1 : 0;
  }

  /// Whether a manifest path belongs to a site's or locked library's reserved directory.
  public static boolean reserved(String path) {
    return path.startsWith(RESERVED + "/", libraryStart(path));
  }

  /// Captures just solved input bytes, without reading ordinary data files.
  public static SiteDirectory.Data capture(Path site, List<String> libraries)
      throws EngineIoException {
    return capture(observe(site, libraries));
  }

  /// Capture the assembly's solved inputs without opening ordinary data files.
  public static SiteDirectory.Data capture(WorldView layout, List<String> libraries)
      throws EngineIoException {
    return capture(observe(layout, libraries));
  }

  /// Couples the binding inventory to exactly those bytes this pass accepted.
  static SiteDirectory.Data capture(Inventory inventory) {
    var bytes = new java.util.LinkedHashMap<String, byte[]>();
    var entries = new ArrayList<Entry>();
    for (Entry entry : inventory.entries()) {
      var read = inventory.read(entry.path());
      read.ifPresent(value -> bytes.put(entry.path(), value));
      entries.add(new Entry(entry.path(), read.isPresent(), entry.requiredSpelling()));
    }
    return new SiteDirectory.Data(bytes, entries);
  }

  /// Checks the directory boundaries before a solve touches a store from a retained binding.
  public static java.util.Optional<org.assemblyengine.engine.core.Finding> firstSpelling(Path site)
      throws IOException {
    var entries = new ArrayList<Entry>();
    boundaries(site, "", entries);
    return entries.stream()
        .filter(e -> !e.requiredSpelling().isEmpty())
        .min(java.util.Comparator.comparing(Entry::path, CodePointOrder.INSTANCE))
        .map(Entry::spellingFinding);
  }

  /// Reports invalid boundary entries without opening or listing their descendants.
  private static boolean boundaries(Path root, String prefix, List<Entry> entries)
      throws IOException {
    if (!Files.isDirectory(root)) return false;
    ReservedPaths.variants(root, prefix, List.of("data"), entries);
    if (!ReservedPaths.listed(root, "data")) return false;
    Path data = root.resolve("data");
    var parent = Files.readAttributes(data, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (parent.isSymbolicLink()) entries.add(new Entry(prefix + "data", false, ""));
    if (!parent.isDirectory()) return false;
    ReservedPaths.variants(
        data,
        prefix + "data/",
        prefix.isEmpty() ? List.of("solved", "stores") : List.of("solved"),
        entries);
    return ReservedPaths.listed(data, "solved");
  }

  /// Only the owner root may be a link. A link concealing the namespace is itself an entry.
  private static void collect(
      Path root,
      String prefix,
      List<Entry> entries,
      java.util.Map<String, ReservedRead> reads,
      Preparation prepare)
      throws EngineIoException {
    Path solved = root.resolve(RESERVED);
    try {
      if (!boundaries(root, prefix, entries)) return;

      Files.walkFileTree(
          solved,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs) {
              if (!directory.equals(solved))
                entries.add(new Entry(prefix + SiteDirectory.relative(root, directory), false, ""));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                throws IOException {
              String identity = prefix + SiteDirectory.relative(root, file);
              boolean acceptedType = solved.equals(file.getParent());
              if (acceptedType) {
                try {
                  reads.put(identity, prepare.observe(root, file));
                } catch (IOException refused) {
                  acceptedType = false;
                }
              }
              entries.add(new Entry(identity, acceptedType, ""));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure) {
              entries.add(new Entry(prefix + SiteDirectory.relative(root, file), false, ""));
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      throw new EngineIoException(prefix + RESERVED, "listing solved files", e);
    }
  }
}
