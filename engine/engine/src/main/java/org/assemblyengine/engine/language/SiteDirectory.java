package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.WorldView;

/// A site directory on disk: which of its files the language reads, and reading and writing them.
/// Symbolic links are not followed, so a linked file or directory is not read, except that a
/// library's own directory is followed when it is a link.
///
/// The scratch-file helpers and [#relative(Path, Path)] are not about sites. They live here because
/// the stores that write beside a site share them.
public final class SiteDirectory {
  static final ScopedValue<Consumer<String>> READ = ScopedValue.newInstance();
  private static final String ROOT = ".";
  // Below the 255 bytes that common file systems allow one name.
  private static final int NAME_LIMIT = 200;
  // For a proposed data file, below `data/`: far past what a design needs, and short enough for a
  // file system to create.
  private static final int PATH_LIMIT = 500;

  /// Where the directories of a site's locked libraries are, relative to the site.
  static final String LIBRARIES = ".ae/libraries/";

  private SiteDirectory() {}

  /// Keep the two headers in the model while walking ordinary designs only under the assembly.
  public static List<String> list(WorldView layout, List<String> libraries)
      throws EngineIoException {
    var found = new ArrayList<String>();
    found.add("world.ae");
    for (String design : list(layout.assemblyRoot())) {
      found.add(layout.assembly() + "/" + design);
    }
    for (String library : libraries) {
      for (String design : list(layout.root().resolve(library))) {
        found.add(library + "/" + design);
      }
    }
    found.sort(CodePointOrder.INSTANCE);
    return List.copyOf(found);
  }

  /// The files the language reads in a site directory, as paths relative to it with `/` separators,
  /// in code point order: `site.ae` and the design files.
  public static List<String> list(Path site) throws EngineIoException {
    return list(site, List.of());
  }

  /// The files the language reads in a site directory as [#list(Path)] gives them, with the design
  /// files of each library whose directory, relative to the site, `libraries` lists. A library's
  /// own directory is followed when it is a link, as the registry follows it, and nothing inside it
  /// is.
  public static List<String> list(Path site, List<String> libraries) throws EngineIoException {
    var found = new ArrayList<String>();
    try {
      Path root = site.toRealPath();
      walk(root, "", found);

      for (String library : libraries) {
        walk(root.resolve(library).toRealPath(), library + "/", found);
      }
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(ROOT, "listing the world", e);
    }

    return Language.files(found, libraries);
  }

  /// The files a run of `ae fmt` chooses from, in code point order: those [#list(Path)] gives and
  /// every kit among the site's data files, whether or not a member names it. A run with no file
  /// argument formats all of them. The reserved directories are no data files: a solver's store is
  /// fingerprinted and a solved file is framed, so a rewrite would break either. A locked library's
  /// files are under `.ae/`, which neither reaches.
  ///
  /// @param named the files the run names, or none for all of them. When it names no kit, `data/`
  ///   is not walked and no kit is given, so a directory there that cannot be read does not end a
  ///   run that has no use for it.
  public static List<String> formattable(Path site, List<String> named) throws EngineIoException {
    if (!named.isEmpty() && named.stream().noneMatch(Formatter::isKit)) {
      return list(site);
    }
    var data = new ArrayList<String>();
    collectData(site, "", data);

    var files = new ArrayList<>(list(site));
    data.stream().filter(Formatter::isKit).forEach(files::add);
    files.sort(CodePointOrder.INSTANCE);
    return List.copyOf(files);
  }

  /// The only editable files are the headers, assembly designs and ordinary assembly kits.
  public static List<String> formattable(WorldView layout, List<String> named)
      throws EngineIoException {
    var paths = new ArrayList<String>();
    paths.add("world.ae");
    for (String local : formattable(layout.assemblyRoot(), named)) {
      paths.add(layout.assembly() + "/" + local);
    }
    paths.sort(CodePointOrder.INSTANCE);
    return List.copyOf(paths);
  }

  /// Resolve an editor URI only within the selected world, its assembly and locked libraries.
  public static Optional<String> editorDocumentPath(
      WorldView layout, List<String> libraries, Path path) throws EngineIoException {
    if (!path.normalize().equals(path)) return Optional.empty();
    var candidate = eligiblePath(layout.root(), libraries, path);
    if (candidate.isEmpty()) return Optional.empty();
    String identity = candidate.orElseThrow();
    if (!Language.worldFile(layout, libraries, identity)) return Optional.empty();
    if (list(layout, libraries).contains(identity)) return candidate;
    return identity.startsWith(layout.assembly() + "/")
            && !identity.equals(layout.assembly() + "/assembly.ae")
            && safeNewPath(layout.root(), libraries, identity)
        ? candidate
        : Optional.empty();
  }

  /// Resolve an assembly's data or a locked library's data to its visible path.
  public static Optional<String> editorDataPath(
      WorldView layout, List<String> libraries, Path path) {
    if (!path.normalize().equals(path)) return Optional.empty();
    if (path.startsWith(layout.assemblyRoot())) {
      return editorDataPath(layout.assemblyRoot(), List.of(), path)
          .map(local -> layout.assembly() + "/" + local);
    }
    return editorDataPath(layout.root(), libraries, path)
        .filter(
            identity -> libraries.stream().anyMatch(library -> identity.startsWith(library + "/")));
  }

  /// Resolves an absolute editor document path to the identity used by capture, or refuses it.
  public static Optional<String> editorDocumentPath(Path site, List<String> libraries, Path path)
      throws EngineIoException {
    Optional<String> candidate = eligiblePath(site, libraries, path);
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    String identity = candidate.get();
    if (Language.files(List.of(identity), libraries).isEmpty()) {
      return Optional.empty();
    }
    return list(site, libraries).contains(identity) || safeNewPath(site, libraries, identity)
        ? Optional.of(identity)
        : Optional.empty();
  }

  /// Why a design file cannot be created at a path relative to the site, or nothing. It has to be
  /// one the language would read there, spelled as binding lists it, outside `site.ae` and the
  /// locked libraries, reached through directories and no link, with nothing at it. Its path is
  /// also held apart from those of other files with letter case and Unicode composition left out,
  /// since a set accepted on a volume that tells two spellings apart could otherwise lose a file on
  /// one that does not.
  ///
  /// @param others the paths of design files that may not be on disk yet
  static String refusedCreation(
      Path site, List<String> libraries, Collection<String> others, String path)
      throws EngineIoException {
    String none = path + " is no design file that the assembly has or could have";
    // No file system takes a NUL in a name, and a path that holds one cannot be resolved.
    if (path.indexOf('\0') >= 0
        || path.equals(Language.SITE_FILE)
        || libraries.stream().anyMatch(library -> path.startsWith(library + "/"))) return none;
    if (Arrays.stream(path.split("/", -1))
        .anyMatch(name -> name.getBytes(StandardCharsets.UTF_8).length > NAME_LIMIT)) {
      return "a name in " + path + " is longer than " + NAME_LIMIT + " bytes of UTF-8";
    }
    // This comes before any question to the volume, which may or may not tell spellings apart.
    if (collides(site, others, path)) {
      return path + " collides with another file when letter case and composition are ignored";
    }
    return free(site, libraries, path) ? "" : none;
  }

  /// Why a new data file cannot be written at `data/` and a path, or nothing. A data file member
  /// has to be able to name it, it may not be in a folder that the Engine keeps, and nothing may be
  /// there or in the way, with letter case and composition left out.
  ///
  /// @param others the other files that it has to leave room for, relative to the site: the open
  ///   documents and the other new files
  /// @param path the path below `data/` as proposed
  public static String refusedDataFile(Path site, Collection<String> others, String path)
      throws EngineIoException {
    if (path.getBytes(StandardCharsets.UTF_8).length > PATH_LIMIT) {
      return "the path is longer than " + PATH_LIMIT + " bytes of UTF-8";
    }
    if (!MemberChecks.dataPath(path)) return "no data file member can name the path";
    var names = Arrays.asList(path.split("/", -1));
    if (names.getFirst().equals("solved") || names.getFirst().equals("stores")) {
      return "the Engine keeps what is in data/" + names.getFirst();
    }
    // A path of this form is ASCII, so a name has as many bytes as characters.
    if (names.stream().anyMatch(name -> name.length() > NAME_LIMIT)) {
      return "a name in the path is longer than " + NAME_LIMIT + " bytes of UTF-8";
    }
    return collides(site, others, "data/" + path)
        ? "a file is there or in the way, or a link is, when letter case and composition are ignored"
        : "";
  }

  /// Whether the path is that of another file, is below one or is a folder on the way to one, with
  /// letter case and composition left out. The files are those given and those the directories of
  /// the site list.
  private static boolean collides(Path site, Collection<String> others, String path)
      throws EngineIoException {
    String folded = fold(path);
    for (String other : others) {
      String held = fold(other);
      if (held.equals(folded) || held.startsWith(folded + "/") || folded.startsWith(held + "/"))
        return true;
    }
    try {
      return occupied(site, List.of(folded.split("/", -1)));
    } catch (IOException e) {
      throw new EngineIoException(ROOT, "listing the world", e);
    }
  }

  /// Whether the site lists a file, or has a document open, at `data/` and the path, with letter
  /// case and composition left out. A folder is no file.
  ///
  /// @param open the paths of the open documents, relative to the site
  /// @param path a path below `data/`, which need not be one that a file can have
  public static boolean holdsDataFile(Path site, Collection<String> open, String path)
      throws EngineIoException {
    String folded = fold("data/" + path);
    if (open.stream().anyMatch(document -> fold(document).equals(folded))) return true;
    try {
      return listsFile(site, List.of(folded.split("/", -1)));
    } catch (IOException e) {
      throw new EngineIoException(ROOT, "listing the world", e);
    }
  }

  /// Whether a directory lists what is no folder under the folded names, going through folders
  /// only.
  private static boolean listsFile(Path directory, List<String> names) throws IOException {
    if (!Files.isDirectory(directory)) return false;
    try (var entries = Files.newDirectoryStream(directory)) {
      for (Path entry : entries) {
        if (!fold(entry.getFileName().toString()).equals(names.getFirst())) continue;
        boolean folder = Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS);
        if (names.size() == 1 && !folder) return true;
        if (names.size() > 1 && folder && listsFile(entry, names.subList(1, names.size()))) {
          return true;
        }
      }
    }
    return false;
  }

  /// Whether a directory lists a file, or a folder, where the folded names would put a new one.
  private static boolean occupied(Path directory, List<String> names) throws IOException {
    try (var entries = Files.newDirectoryStream(directory)) {
      for (Path entry : entries) {
        if (!fold(entry.getFileName().toString()).equals(names.getFirst())) continue;
        if (names.size() == 1 || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return true;
        if (occupied(entry, names.subList(1, names.size()))) return true;
      }
    }
    return false;
  }

  /// A path with letter case and composition left out, the same on every machine. Decomposing first
  /// gives a composed letter and its parts the same case mappings. Lowering before raising brings a
  /// capital sharp s to the pair of letters that raising the small one gives.
  private static String fold(String path) {
    return Normalizer.normalize(path, Normalizer.Form.NFD)
        .toLowerCase(Locale.ROOT)
        .toUpperCase(Locale.ROOT)
        .toLowerCase(Locale.ROOT);
  }

  /// Whether the volume has nothing at the path and a design file could be written there. The
  /// volume may take names for one another that differ in more than letter case and composition,
  /// and is asked for those.
  private static boolean free(Path site, List<String> libraries, String path)
      throws EngineIoException {
    Path root = site.toAbsolutePath().normalize();
    Path file = root.resolve(path);
    if (!editorDocumentPath(root, libraries, file).equals(Optional.of(path))
        || Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return false;
    for (Path above = file.getParent(); above != null && !above.equals(root); ) {
      if (Files.exists(above, LinkOption.NOFOLLOW_LINKS)
          && !Files.isDirectory(above, LinkOption.NOFOLLOW_LINKS)) return false;
      above = above.getParent();
    }
    return true;
  }

  /// Resolves a data file path using the same roots and link rules as data capture.
  public static Optional<String> editorDataPath(Path site, List<String> libraries, Path path) {
    Optional<String> reserved = watchedSolved(site, libraries, path);
    if (reserved.isPresent()) return reserved;
    Optional<String> candidate = eligiblePath(site, libraries, path);
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    String identity = candidate.get();
    if (privateStore(identity)) return Optional.empty();
    boolean data =
        identity.startsWith("data/")
            || libraries.stream().anyMatch(library -> identity.startsWith(library + "/data/"));
    Path file = site.resolve(identity);
    return data
            && (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || safeNewPath(site, libraries, identity))
        ? candidate
        : Optional.empty();
  }

  /// Resolves a kit's path as a data file's is resolved, except that nothing under `data/solved/`
  /// of the site or of a library is a kit. [#editorDataPath] answers for those entries because a
  /// change to one concerns the file watcher.
  public static Optional<String> editorKitPath(Path site, List<String> libraries, Path path)
      throws EngineIoException {
    return editorDataPath(site, libraries, path)
        .filter(Formatter::isKit)
        .filter(kit -> !SolvedFiles.reserved(kit));
  }

  /// The entry itself can invalidate binding, even if it is a directory or a dangling link.
  private static Optional<String> watchedSolved(Path site, List<String> libraries, Path path) {
    if (!path.isAbsolute() || !path.normalize().equals(path) || path.getParent() == null)
      return Optional.empty();
    Path root = site.toAbsolutePath().normalize();
    if (!path.startsWith(root) || path.equals(root)) return Optional.empty();
    Path owner = ownerRoot(root, libraries, path);
    Path below = owner.relativize(path);
    if (below.toString().isEmpty() || !below.getName(0).toString().equals("data"))
      return Optional.empty();
    if (below.getNameCount() > 1 && !below.getName(1).toString().equals("solved"))
      return Optional.empty();
    if (!path.getParent().equals(root) && eligiblePath(site, libraries, path.getParent()).isEmpty())
      return Optional.empty();
    return Optional.of(relative(root, path));
  }

  /// Only the site root and locked library roots own reserved data directories.
  private static Path ownerRoot(Path site, List<String> libraries, Path path) {
    for (String library : libraries) {
      Path owner = site.resolve(library);
      if (path.startsWith(owner)) return owner;
    }
    return site;
  }

  /// Rejects escapes and forbidden links before normalizing a path beneath the site.
  private static Optional<String> eligiblePath(Path site, List<String> libraries, Path path) {
    Path root = site.toAbsolutePath().normalize();
    if (!path.isAbsolute()
        || !path.startsWith(root)
        || path.getNameCount() <= root.getNameCount()) {
      return Optional.empty();
    }

    Optional<String> below =
        walked(root, libraries, path.subpath(root.getNameCount(), path.getNameCount()));
    if (below.isEmpty()) {
      return Optional.empty();
    }

    Path absolute = root.resolve(below.get());
    Path owner = ownerRoot(root, libraries, absolute);
    return ReservedPaths.correction(relative(owner, absolute), owner, root).isEmpty()
        ? Optional.of(relative(root, absolute))
        : Optional.empty();
  }

  /// A path below the root with `.` and `..` applied, or nothing when `..` leaves the root or a
  /// library's directory, or a link other than a library's directory is on the way.
  ///
  /// The volume is asked about a name only while the folder that holds it is there. Nothing is
  /// below a name that is not there or cannot be asked for, and asking would copy a path of many
  /// folders once for each of them.
  private static Optional<String> walked(Path root, List<String> libraries, Path path) {
    var names = new ArrayList<String>();
    // The path of the leading names that are there, and how many they are.
    Path present = root;
    int depth = 0;

    for (Path name : path) {
      String text = name.toString();
      if (text.equals("..")) {
        if (names.isEmpty() || libraries.contains(String.join("/", names))) {
          return Optional.empty();
        }
        names.removeLast();
        if (depth > names.size()) {
          present = Objects.requireNonNull(present.getParent(), "a folder below the root");
          depth--;
        }
      } else if (!text.equals(".")) {
        names.add(text);
        if (depth < names.size() - 1) continue;
        Path next = present.resolve(name);
        if (Files.isSymbolicLink(next) && !libraries.contains(String.join("/", names))) {
          return Optional.empty();
        }
        if (Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
          present = next;
          depth++;
        }
      }
    }

    return Optional.of(String.join("/", names));
  }

  /// The effective designs and the disk bytes, or absence, of each accepted open design, and of
  /// each open kit once [SiteDirectory#captureOpen] has added them.
  public static final class Capture {
    private final Map<String, byte[]> effective;
    private final Map<String, byte[]> disk;
    private final Set<String> absent;

    private Capture(Map<String, byte[]> effective, Map<String, byte[]> disk, Set<String> absent) {
      this.effective = copyBytes(effective);
      this.disk = copyBytes(disk);
      this.absent = Set.copyOf(absent);
    }

    /// The effective design bytes.
    public Map<String, byte[]> effective() {
      return copyBytes(effective);
    }

    /// A missing or invalid header cannot supply a dimension for selecting a snapshot.
    public Optional<String> dimension(WorldView layout) {
      String path = layout.assembly() + "/assembly.ae";
      if (!effective.containsKey("world.ae") || !effective.containsKey(path)) {
        return Optional.empty();
      }
      try {
        SiteCheck.checkWorld(layout, effective.get("world.ae"));
        return Optional.of(SiteCheck.assembly(layout, path, effective.get(path)).dimension());
      } catch (IllegalArgumentException invalid) {
        // Binding reports the error at the header.
        return Optional.empty();
      }
    }

    /// The disk bytes of open designs and kits that exist.
    public Map<String, byte[]> disk() {
      return copyBytes(disk);
    }

    /// The paths of open designs and kits absent from disk.
    public Set<String> absent() {
      return absent;
    }
  }

  private static Map<String, byte[]> copyBytes(Map<String, byte[]> source) {
    var copy = new LinkedHashMap<String, byte[]>();
    source.forEach((path, bytes) -> copy.put(path, bytes.clone()));
    return java.util.Collections.unmodifiableMap(copy);
  }

  /// The physical path of a locally bound data file. Locked library inputs already carry their own
  /// world-relative directory.
  public static String dataPath(WorldView layout, String path) {
    return path.startsWith("data/") ? layout.assembly() + "/" + path : path;
  }

  /// Only a selected candidate needs a design walk. A vanished listed file makes coverage
  /// uncertain, even if it would have been the only claimant.
  public static Capture captureDesigns(OpenedWorld layout, List<String> libraries)
      throws EngineIoException {
    var files = new LinkedHashMap<>(layout.headers());
    for (String path : list(layout, libraries)) {
      if (files.containsKey(path)) continue;
      files.put(
          path,
          readListed(layout.root(), path)
              .orElseThrow(() ->
                  new EngineIoException(
                      path, "reading the design", new NoSuchFileException(path))));
    }
    return new Capture(files, Map.of(), Set.of());
  }

  /// Read only the two headers when a selector needs no component load or design walk. Apply the
  /// same buffer and disk rules as the full capture, without admitting new or linked headers.
  public static Capture captureHeaders(WorldView layout, Map<String, byte[]> buffers)
      throws EngineIoException {
    var headers = List.of("world.ae", layout.assembly() + "/assembly.ae");
    return capture(layout.root(), List.of(), buffers, headers, headers, headers);
  }

  /// Capture source identities at their visible paths. Only ordinary designs can be created through
  /// an open buffer, and a path that changes when normalized is inadmissible.
  public static Capture captureWithDisk(
      WorldView layout, List<String> libraries, Map<String, byte[]> buffers)
      throws EngineIoException {
    var headers = List.of("world.ae", layout.assembly() + "/assembly.ae");
    var disk = list(layout, libraries);
    var paths = new java.util.LinkedHashSet<>(disk);
    for (String path : buffers.keySet()) {
      if (Language.worldFile(layout, libraries, path)
          && !headers.contains(path)
          && !path.contains("\\")
          && !path.contains("//")
          && safeNewPath(layout.root(), libraries, path)) {
        paths.add(path);
      }
    }
    return capture(
        layout.root(),
        libraries,
        buffers,
        disk,
        paths.stream().sorted(CodePointOrder.INSTANCE).toList(),
        headers);
  }

  /// Open files use visible names, while local data members retain their assembly-relative spelling
  /// and library members already carry the locked library root.
  public static Opened captureOpen(
      WorldView layout, List<String> libraries, Map<String, byte[]> buffers)
      throws EngineIoException {
    var designs = captureWithDisk(layout, libraries, buffers);
    var data = captureData(layout, libraries);
    var bytes = new LinkedHashMap<>(data.bytes());
    var disk = new LinkedHashMap<>(designs.disk);
    var absent = new java.util.LinkedHashSet<>(designs.absent);
    for (var buffer : buffers.entrySet()) {
      String visible = buffer.getKey();
      if (!Formatter.isKit(visible)) continue;
      String prefix = layout.assembly() + "/";
      String path = visible.startsWith(prefix) ? visible.substring(prefix.length()) : visible;
      byte[] file = data.bytes().get(path);
      if (file == null || !visible.equals(dataPath(layout, path))) continue;
      disk.put(visible, file);
      if (Utf8.decode(visible, file) instanceof Utf8.Decoded.Valid)
        bytes.put(path, buffer.getValue().clone());
    }
    return new Opened(new Capture(designs.effective, disk, absent), new Data(bytes, data.solved()));
  }

  /// Captures the design files with open buffers overlaid, preserving invalid disk UTF-8, and the
  /// disk view beside it, in one read, so a later disk change cannot alter the open-file record. An
  /// open design that is not yet on disk participates when no symbolic link leads to its path. A
  /// buffer of another kind of file is left to [#captureOpen].
  public static Capture captureWithDisk(
      Path site, List<String> libraries, Map<String, byte[]> buffers) throws EngineIoException {
    List<String> disk = list(site, libraries);
    var paths = new ArrayList<>(disk);
    for (String buffer : buffers.keySet()) {
      Path absolute = site.resolve(buffer);
      Path owner = ownerRoot(site, libraries, absolute);
      if (ReservedPaths.correction(relative(owner, absolute), owner, site).isEmpty())
        paths.add(buffer);
    }
    return capture(
        site,
        libraries,
        buffers,
        disk,
        Language.files(paths.stream().distinct().toList(), libraries),
        List.of());
  }

  /// Read each listed source once and retain disk evidence alongside accepted buffers.
  private static Capture capture(
      Path site,
      List<String> libraries,
      Map<String, byte[]> buffers,
      List<String> disk,
      List<String> paths,
      List<String> headers)
      throws EngineIoException {
    Set<String> diskPaths = Set.copyOf(disk);
    var captured = new LinkedHashMap<String, byte[]>();
    var diskBytes = new LinkedHashMap<String, byte[]>();
    var absent = new java.util.LinkedHashSet<String>();

    for (String path : paths) {
      // A header must already exist on disk, even if it vanishes after the walk.
      boolean header = headers.contains(path);
      if (header) {
        Path file = site.resolve(path);
        if (eligiblePath(site, List.of(), file).isEmpty()
            || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
      }
      Optional<byte[]> listed =
          diskPaths.contains(path) ? readListed(site, path) : Optional.empty();
      if (listed.isPresent()) {
        byte[] bytes = listed.orElseThrow();
        byte[] buffer = buffers.get(path);
        if (buffer != null) {
          diskBytes.put(path, bytes);
        }
        captured.put(
            path,
            buffer != null && Utf8.decode(path, bytes) instanceof Utf8.Decoded.Valid
                ? buffer.clone()
                : bytes);
      } else if (!header && buffers.containsKey(path) && safeNewPath(site, libraries, path)) {
        captured.put(path, buffers.get(path).clone());
        absent.add(path);
      }
    }

    return new Capture(captured, diskBytes, absent);
  }

  /// The designs and the data of an editor compile.
  public record Opened(Capture designs, Data data) {}

  /// Captures the designs as [#captureWithDisk] does and the data as [#captureData] does, with the
  /// text of each open kit in place of its file, by the rule for a design: invalid disk UTF-8 is
  /// kept. The disk view gets what disk holds of each open kit. A kit that is not on disk adds no
  /// data, so a member that names it is still missing.
  public static Opened captureOpen(Path site, List<String> libraries, Map<String, byte[]> buffers)
      throws EngineIoException {
    Capture designs = captureWithDisk(site, libraries, buffers);
    Data data = captureData(site, libraries);
    var bytes = new LinkedHashMap<>(data.bytes());
    var disk = new LinkedHashMap<>(designs.disk);
    var absent = new java.util.LinkedHashSet<>(designs.absent);
    for (var buffer : buffers.entrySet()) {
      String path = buffer.getKey();
      if (!isKitOf(site, libraries, path)) continue;
      byte[] file = data.bytes().get(path);
      if (file == null) {
        absent.add(path);
        continue;
      }
      disk.put(path, file);
      if (Utf8.decode(path, file) instanceof Utf8.Decoded.Valid) {
        bytes.put(path, buffer.getValue().clone());
      }
    }

    return new Opened(new Capture(designs.effective, disk, absent), new Data(bytes, data.solved()));
  }

  /// The bytes a compile reads for an open kit it captured no data for: the open text, unless the
  /// kit's file is not UTF-8. A path that no file can be read at, since nothing is there, a file
  /// stands where a folder would or the name is too long, holds a kit that is not saved yet. No
  /// inspection listed the path, so a failure here says nothing is wrong with the site.
  public static byte[] openKitText(Path site, String path, byte[] buffer) {
    try {
      byte[] file = Files.readAllBytes(site.resolve(path));
      return Utf8.decode(path, file) instanceof Utf8.Decoded.Valid ? buffer.clone() : file;
    } catch (IOException notSaved) {
      return buffer.clone();
    }
  }

  /// Whether a path relative to the site names a kit of it or of one of its libraries, which an
  /// open document can stop doing when its library leaves the lock.
  public static boolean isKitOf(Path site, List<String> libraries, String path)
      throws EngineIoException {
    Path file = site.toAbsolutePath().normalize().resolve(path);
    return editorKitPath(site, libraries, file).filter(path::equals).isPresent();
  }

  /// Whether an absent design path stays beneath its site or locked library without a link.
  private static boolean safeNewPath(Path site, Collection<String> libraries, String path) {
    Path relative = Path.of(path);
    if (relative.isAbsolute()
        || relative.startsWith("..")
        || !relative.normalize().equals(relative)) {
      return false;
    }

    Path current = site;
    String below = path;
    for (String library : libraries) {
      if (path.startsWith(library + "/")) {
        current = site.resolve(library);
        below = path.substring(library.length() + 1);
        break;
      }
    }
    for (Path name : Path.of(below)) {
      current = current.resolve(name);
      if (Files.isSymbolicLink(current)) {
        return false;
      }
      // Nothing is below a name that is not there or cannot be asked for, and going on would copy a
      // path of many folders once for each of them.
      if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
        return true;
      }
    }
    return false;
  }

  /// Regular file contents and all reserved entries from the same inspection.
  public record Data(Map<String, byte[]> bytes, List<SolvedFiles.Entry> solved) {
    public Data {
      bytes = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(bytes));
      solved = List.copyOf(solved);
    }

    /// The capture with proposed solved files standing in place of those on disk.
    ///
    /// @param proposed the bytes of each proposed file, by its path under the site
    public Data with(Map<String, byte[]> proposed) {
      if (proposed.isEmpty()) return this;
      var merged = new LinkedHashMap<>(bytes);
      merged.putAll(proposed);
      var entries = new TreeMap<String, SolvedFiles.Entry>(CodePointOrder.INSTANCE);
      solved.forEach(entry -> entries.put(entry.path(), entry));
      proposed.keySet().forEach(path -> entries.put(path, new SolvedFiles.Entry(path, true, "")));
      return new Data(merged, List.copyOf(entries.values()));
    }
  }

  /// A world capture keeps data keys in the same namespace as the assembly's bound members.
  public static Data captureData(WorldView layout, List<String> libraries)
      throws EngineIoException {
    var paths = dataPaths(layout.root(), layout.assemblyRoot(), libraries);
    var bytes = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String path : paths) {
      readListed(layout.root(), dataPath(layout, path))
          .ifPresent(listed -> bytes.put(path, listed));
    }
    var solved = SolvedFiles.capture(SolvedFiles.observe(layout, libraries));
    bytes.putAll(solved.bytes());
    return new Data(bytes, solved.solved());
  }

  /// Captures regular data files other than private stores under the site and locked libraries,
  /// without following links below either root. A library directory itself may be a link.
  public static Data captureData(Path site, List<String> libraries) throws EngineIoException {
    var paths = dataPaths(site, site, libraries);
    var bytes = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String path : paths) {
      readListed(site, path).ifPresent(listed -> bytes.put(path, listed));
    }
    var solved = SolvedFiles.capture(site, libraries);
    bytes.putAll(solved.bytes());
    return new Data(bytes, solved.solved());
  }

  /// List ordinary data under the assembly and locked libraries, without reading file contents. The
  /// names use the namespace of the bound members, as in a full editor capture.
  public static List<String> dataPaths(Path site, Path assembly, List<String> libraries)
      throws EngineIoException {
    var paths = new ArrayList<String>();
    collectData(assembly, "", paths);
    for (String library : libraries) {
      collectData(site.resolve(library), library + "/", paths);
    }
    return paths;
  }

  /// Adds paths of regular files below one root's data directory.
  private static void collectData(Path root, String prefix, List<String> paths)
      throws EngineIoException {
    Path data = root.resolve(Language.DATA_DIRECTORY);
    try {
      if (!ReservedPaths.listed(root, "data")
          || !Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)) return;
      Files.walkFileTree(
          data,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(
                Path directory, BasicFileAttributes attributes) {
              return reservedChild(data, directory, prefix)
                  ? FileVisitResult.SKIP_SUBTREE
                  : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
              if (attributes.isRegularFile() && !reservedChild(data, file, prefix)) {
                paths.add(prefix + Language.DATA_DIRECTORY + "/" + relative(data, file));
              }
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException failure)
                throws IOException {
              if (reservedChild(data, file, prefix) || vanished(data, file, failure)) {
                return FileVisitResult.CONTINUE;
              }
              throw new EngineIoException(
                  prefix + Language.DATA_DIRECTORY + "/" + relative(data, file),
                  "listing the world",
                  failure);
            }
          });
    } catch (EngineIoException e) {
      throw e;
    } catch (IOException e) {
      throw new EngineIoException(prefix + Language.DATA_DIRECTORY, "listing the world", e);
    }
  }

  /// Adds the regular files under a directory to `found`, each as `prefix` and its path relative to
  /// the directory, skipping each directory `Language.skipsDirectory` skips.
  private static void walk(Path start, String prefix, List<String> found) throws IOException {
    Files.walkFileTree(
        start,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
            String relative = relative(start, directory);
            boolean skipped =
                !relative.isEmpty()
                    && (Language.skipsDirectory(relative)
                        || ReservedPaths.spelling(relative, "data"));
            return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (attributes.isRegularFile()) {
              found.add(prefix + relative(start, file));
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(Path file, IOException failure)
              throws IOException {
            if (vanished(start, file, failure)) return FileVisitResult.CONTINUE;
            String relative = prefix + relative(start, file);
            String path = relative.isEmpty() ? ROOT : relative;
            throw new EngineIoException(path, "listing the world", failure);
          }
        });
  }

  /// Whether an entry left its directory after the walk of `start` named it, as the scratch file of
  /// an editor's save does. The site no longer has it, so the inspection answers as if it had begun
  /// a moment later. The directory walked must itself exist.
  private static boolean vanished(Path start, Path entry, IOException failure) {
    return failure instanceof NoSuchFileException && !entry.equals(start);
  }

  /// The bytes of a file an inspection listed, or empty when it has vanished since.
  private static Optional<byte[]> readListed(Path site, String file) throws EngineIoException {
    try {
      return Optional.of(readBytes(site, file));
    } catch (NoSuchFileException gone) {
      return Optional.empty();
    } catch (IOException e) {
      throw new EngineIoException(file, "reading the file", e);
    }
  }

  /// Count physical reads at the file boundary, including headers that a capture later reuses.
  static byte[] readBytes(Path site, String file) throws IOException {
    var bytes = Files.readAllBytes(site.resolve(file));
    if (READ.isBound()) READ.get().accept(file);
    return bytes;
  }

  /// A site-relative path in the component store namespace, never a member's data file.
  static boolean privateStore(String path) {
    return path.equals("data/stores") || path.startsWith("data/stores/");
  }

  /// Whether a missing data member belongs in the editor input manifest.
  public static boolean recordAbsence(Path site, List<String> libraries, String path) {
    if (privateStore(path)) return false;
    Path absolute = site.resolve(path);
    Path owner = ownerRoot(site, libraries, absolute);
    return ReservedPaths.correction(relative(owner, absolute), owner, site).isEmpty();
  }

  /// Excludes both reserved namespaces and misspellings from ordinary data capture.
  private static boolean reservedChild(Path data, Path entry, String prefix) {
    if (!data.equals(entry.getParent())) return false;
    String name = entry.getFileName().toString();
    return ReservedPaths.spelling(name, "solved")
        || (prefix.isEmpty() && ReservedPaths.spelling(name, "stores"));
  }

  /// Whether a path relative to the site, with `/` separators, is a regular file of the site that
  /// no symbolic link leads to or is. A path in a library's directory, which `libraries` lists as
  /// [#list(Path, List)] takes it, is counted from that directory, which is followed when it is a
  /// link: only a link below it refuses the path. A path under `.ae/libraries/` that is in none of
  /// the listed directories names no file of the site, whatever is there, since the directory of a
  /// library stays on disk after the lock stops naming it. It reads no byte of the file.
  public static boolean isDataFile(Path site, List<String> libraries, String path) {
    if (privateStore(path)) return false;
    Optional<String> owner =
        libraries.stream().filter(library -> path.startsWith(library + "/")).findFirst();
    if (owner.isEmpty() && path.startsWith(LIBRARIES)) return false;
    Path current = owner.map(site::resolve).orElse(site);
    String below = owner.map(library -> path.substring(library.length() + 1)).orElse(path);
    if (!ReservedPaths.correction(below, current, site).isEmpty()) return false;
    if (below.equals("data") || below.startsWith("data/")) {
      boolean listed;
      try {
        listed =
            ReservedPaths.listed(current, "data")
                && (!(below.equals("data/solved") || below.startsWith("data/solved/"))
                    || ReservedPaths.listed(current.resolve("data"), "solved"));
      } catch (IOException unavailable) {
        // Existence is a predicate; an unlistable directory authorizes no data path.
        listed = false;
      }
      if (!listed) return false;
    }

    for (Path name : Path.of(below)) {
      current = current.resolve(name);
      // Nothing is below a name that is not there or cannot be asked for, and going on would copy a
      // path of many folders once for each of them.
      if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(current)) {
        return false;
      }
    }

    return Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS);
  }

  /// The bytes of a file of the site, given as `list` gives it.
  public static byte[] read(Path site, String file) throws EngineIoException {
    try {
      return readBytes(site, file);
    } catch (IOException e) {
      throw new EngineIoException(file, "reading the file", e);
    }
  }

  /// Replaces a file of the site with new bytes.
  public static void write(Path site, String file, byte[] bytes) throws EngineIoException {
    try {
      Files.write(site.resolve(file), bytes);
    } catch (IOException e) {
      throw new EngineIoException(file, "writing the file", e);
    }
  }

  /// A new empty file under an unused name that starts with the prefix, for a store to fill and
  /// move into place. The file gets the permissions that creating a file plainly gets, which follow
  /// the process umask; `Files.createTempFile` would fix them at owner-only.
  public static Path createScratchFile(Path directory, String prefix) throws IOException {
    return createUnused(directory, prefix, Files::createFile);
  }

  /// A new empty directory under an unused name that starts with the prefix, with the permissions
  /// that creating a directory plainly gets, which follow the process umask.
  public static Path createScratchDirectory(Path directory, String prefix) throws IOException {
    return createUnused(directory, prefix, Files::createDirectory);
  }

  /// The names are counted up from zero, never drawn at random, and the exclusive creation settles
  /// a race with another process for a name.
  private static Path createUnused(Path directory, String prefix, Creation creation)
      throws IOException {
    for (long count = 0; ; count++) {
      Optional<Path> created = createIfUnused(directory.resolve(prefix + count + ".tmp"), creation);
      if (created.isPresent()) {
        return created.get();
      }
    }
  }

  /// The created path, or empty when the name is in use, so the next one is tried.
  private static Optional<Path> createIfUnused(Path path, Creation creation) throws IOException {
    try {
      return Optional.of(creation.create(path));
    } catch (FileAlreadyExistsException _) {
      return Optional.empty();
    } catch (AccessDeniedException denied) {
      // Windows denies access, and does not say the name exists, when a directory has it already.
      if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
        return Optional.empty();
      }

      throw denied;
    }
  }

  /// How a scratch file or directory is created at a path: plainly, with no mode given.
  @FunctionalInterface
  private interface Creation {
    /// Creates the file or directory at the path, and fails when something is already there.
    Path create(Path path) throws IOException;
  }

  /// A path under a root, relative to it. The root's own path is empty, and a path in it uses `/`
  /// whatever the platform's separator.
  public static String relative(Path root, Path path) {
    List<String> names = new ArrayList<>();
    root.relativize(path).forEach(name -> names.add(name.toString()));

    return String.join("/", names);
  }
}
