package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;

/// One sorted inventory of managed paths. Connection configuration and unrelated files stay local.
public final class SiteInventory {
  private static final List<String> MANAGED =
      List.of("site.ae", "ae.lock", "data", "index", "receipts", ".ae");
  private static final Set<String> PENDING =
      Set.of(
          ".ae/.publish-pending",
          ".ae/.protections-next",
          ".ae/.protections-previous",
          ".ae/.protections-absent",
          ".ae/index/pending.json",
          "receipts/.ae-conversion");
  private static final Set<String> QUEUES = Set.of(".ae/fetches", ".ae/fidelity");
  private static final Set<String> LOCKS =
      Set.of(
          ".ae/.publish.lock",
          ".ae/snapshots/.plan.lock",
          ".ae/snapshots/.fetch.lock",
          ".ae/snapshots/.prune.lock");

  private final Path root;
  private final Map<String, ArchiveEntry> entries = new TreeMap<>(CodePointOrder.INSTANCE);
  private final List<String> refusals = new ArrayList<>();
  private final List<String> gaps = new ArrayList<>();
  private final List<String> retained = new ArrayList<>();

  private SiteInventory(Path root) {
    this.root = root;
  }

  /// The legacy language owns design discovery, including its exclusions for private directories.
  public static SiteInventory original(Path root, String assembly) throws IOException {
    AcceptJournal.checkPending(root);
    var inventory = new SiteInventory(root);
    inventory.checkRetained(assembly);
    for (String target :
        List.of("world.ae", "world.lock", ".ae-world", assembly, ".ae-conversion")) {
      if (!Files.notExists(root.resolve(target), LinkOption.NOFOLLOW_LINKS)) {
        inventory.refusals.add(target);
      }
    }
    for (String path : MANAGED) {
      if (!Files.notExists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
        inventory.collect(path);
      }
    }
    for (String design : SiteDirectory.list(root)) {
      inventory.include(design);
      int slash = design.lastIndexOf('/');
      while (slash >= 0) {
        String parent = design.substring(0, slash);
        if (!inventory.entries.containsKey(parent)) inventory.include(parent);
        slash = parent.lastIndexOf('/');
      }
    }
    ArchiveEntry.validate(inventory.entries());
    inventory.retainMixedDirectories();
    if (!LegacyJobs.settled(root, inventory.entries(), inventory.gaps))
      inventory.refusals.add(LegacyJobs.ROOT);
    return inventory;
  }

  /// Check the entire exposed tree, including visible paths omitted by design discovery.
  private void checkRetained(String assembly) throws IOException {
    try (var paths = Files.walk(root)) {
      for (Path path : paths.sorted().toList()) {
        if (path.equals(root)) continue;
        String relative = SiteDirectory.relative(root, path);
        if (relative.equals(".git") || relative.startsWith(".git/")) continue;
        if (Files.isSymbolicLink(path)) refusals.add(relative);
        if (root.equals(path.getParent())
            && ArchiveEntry.fold(relative).equals(ArchiveEntry.fold(assembly)))
          refusals.add(relative);
        if (path.endsWith("site.ae")
            && !relative.equals("site.ae")
            && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          if (declaresSite(path)) refusals.add(relative);
        }
      }
    }
  }

  /// A library design can use this filename without declaring an original root.
  private static boolean declaresSite(Path path) throws IOException {
    var parsed =
        org.assemblyengine.engine.language.SourceReader.read("site.ae", Files.readAllBytes(path));
    if (!(parsed
        instanceof
        org.assemblyengine.engine.core.Outcome.Done<org.assemblyengine.engine.language.Parsed>
            done)) return false;
    return done.value().blocks().stream()
        .anyMatch(block ->
            block.type().text().equals("site")
                && block.body().entries().stream()
                    .anyMatch(entry ->
                        entry
                                instanceof
                                org.assemblyengine.engine.language.syntax.Syntax.Member member
                            && member.name().text().equals("language")));
  }

  /// Include every live input when deciding whether undo still has its original target.
  public static SiteInventory converted(WorldView layout) throws IOException {
    var inventory = new SiteInventory(layout.root());
    for (String path : List.of("world.ae", "world.lock", layout.assembly(), ".ae-world")) {
      if (!Files.notExists(inventory.root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
        inventory.collect(path);
      }
    }
    ArchiveEntry.validate(inventory.entries());
    return inventory;
  }

  /// A design directory can also hold unrelated files. Keep it and all its ancestors in place.
  private void retainMixedDirectories() throws IOException {
    var keep = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    for (var entry : entries.values()) {
      String path = entry.path();
      if (entry.fingerprint().isPresent() || !designDirectory(path)) continue;
      try (var children = Files.list(root.resolve(path))) {
        if (children.anyMatch(child -> !entries.containsKey(SiteDirectory.relative(root, child)))) {
          String folder = path;
          while (keep.add(folder) && folder.contains("/")) {
            folder = folder.substring(0, folder.lastIndexOf('/'));
          }
        }
      }
    }
    retained.addAll(keep);
  }

  /// Only ordinary design parents can be shared with untracked files.
  public static boolean designDirectory(String path) {
    return !path.startsWith(".") && !MANAGED.contains(path.split("/", 2)[0]);
  }

  /// Original parents shared with unrelated files.
  public List<String> retained() {
    return List.copyOf(retained);
  }

  /// Include a retained original parent as a directory, without claiming its unrelated contents.
  public void retained(String path) throws IOException {
    if (!entries.containsKey(path)
        && Files.isDirectory(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
      include(path);
    }
  }

  /// Inspect before descent so a link, special file or nested mount cannot contribute bytes.
  private void collect(String path) throws IOException {
    ArchiveEntry entry = include(path);
    if (PENDING.contains(path)
        || (path.startsWith(".ae/index/")
            && !path.equals(".ae/index/lock")
            && !(path.equals(".ae/index/staged") && entry.fingerprint().isEmpty()))) {
      refusals.add(path);
    }
    if (entry.fingerprint().isPresent()) return;
    try (var children = Files.list(root.resolve(path))) {
      var names =
          children
              .map(child -> SiteDirectory.relative(root, child))
              .sorted(CodePointOrder.INSTANCE)
              .toList();
      if (QUEUES.contains(path) && !names.isEmpty()) refusals.add(path);
      for (String name : names) collect(name);
    }
  }

  /// A managed path must resolve to the same spelling on the same filesystem.
  private ArchiveEntry include(String path) throws IOException {
    Path current = root.resolve(path);
    var attrs = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (attrs.isSymbolicLink() || !Files.getFileStore(root).equals(Files.getFileStore(current))) {
      throw new IOException("Unsafe input: " + path);
    }
    if (!SiteDirectory.relative(root.toRealPath(), current.toRealPath()).equals(path)) {
      throw new IOException("Input has an ambiguous spelling: " + path);
    }
    ArchiveEntry entry = ArchiveEntry.inspect(root, path);
    entries.put(path, entry);
    return entry;
  }

  /// Check each existing parent without following links or crossing a filesystem boundary.
  public static java.util.Optional<ArchiveEntry> legacyLock(Path root) throws IOException {
    var inventory = new SiteInventory(root);
    for (String parent : List.of(".ae", ".ae/index")) {
      if (Files.notExists(root.resolve(parent), LinkOption.NOFOLLOW_LINKS)) {
        return java.util.Optional.empty();
      }
      if (inventory.include(parent).fingerprint().isPresent()) {
        throw new IOException("Unsafe lock directory: " + parent);
      }
    }
    if (Files.notExists(root.resolve(LockedInput.LOCK), LinkOption.NOFOLLOW_LINKS)) {
      return java.util.Optional.empty();
    }
    return java.util.Optional.of(inventory.include(LockedInput.LOCK));
  }

  /// Keep both original writer locks and their parents in place.
  public static boolean incidental(String path) {
    return path.equals(".ae")
        || path.equals(".ae/index")
        || path.equals(LockedInput.LOCK)
        || path.equals(LockedInput.ACCEPT);
  }

  /// A parent is incidental only when its known lock exists and is empty.
  public static boolean lockParent(ArchiveEntry entry, List<ArchiveEntry> before) {
    if (entry.fingerprint().isPresent()) return false;
    String path = entry.path();
    if (!path.equals(".ae-world/ownership") && !path.equals(".ae-world/snapshots")) return false;
    return before.stream()
        .anyMatch(candidate -> worldLock(candidate) && candidate.path().startsWith(path + "/"));
  }

  /// Require the lock path before treating its parents as incidental. The file itself must pass
  /// assemblyLock so that an occupied lock is reported at its own path.
  public static boolean hasAssemblyLockPath(String assembly, List<ArchiveEntry> before) {
    return before.stream()
        .anyMatch(entry -> entry.path().equals(assembly + "/" + LockedInput.LOCK));
  }

  /// A legacy client opened inside the assembly can create the same empty lock as at the root. Only
  /// that exact chain is incidental. A file under it, a link or a nonempty lock is evidence.
  public static boolean assemblyLock(String assembly, ArchiveEntry entry) {
    String path = entry.path();
    if (path.equals(assembly + "/.ae") || path.equals(assembly + "/.ae/index")) {
      return entry.fingerprint().isEmpty();
    }
    return path.equals(assembly + "/.ae/index/lock")
        && entry.fingerprint().isPresent()
        && entry.size() == 0;
  }

  /// A read can also create an empty lock in the active store. It disappears with that store.
  public static boolean worldLock(ArchiveEntry entry) {
    return entry.fingerprint().isPresent()
        && entry.size() == 0
        && (entry.path().equals(".ae-world/ownership/lock")
            || (entry.path().startsWith(".ae-world/")
                && LOCKS.contains(".ae/" + entry.path().substring(".ae-world/".length()))));
  }

  /// The archive retains these bytes even though no active cache or lock is imported.
  static boolean transientInput(String path) {
    return LOCKS.contains(path)
        || path.equals(".ae/index/staged")
        || path.equals(".ae/scene")
        || path.startsWith(".ae/scene/")
        || path.equals(LegacyJobs.ROOT)
        || path.startsWith(LegacyJobs.ROOT + "/")
        || QUEUES.contains(path);
  }

  /// The checked inputs in path order.
  public List<ArchiveEntry> entries() {
    return List.copyOf(entries.values());
  }

  /// Temporary lock paths are supplied solely by the operation holding the lock.
  public void omitTemporary(List<String> paths) {
    for (String path : paths) entries.remove(path);
  }

  /// Paths that prevent conversion.
  public List<String> refusals() {
    return List.copyOf(refusals);
  }

  /// Missing evidence recorded by the original readers.
  public List<String> gaps() {
    return List.copyOf(gaps);
  }

  /// A missing file is a gap, including the case of a missing historical plan manifest.
  public java.util.Optional<String> fingerprint(String path) {
    return java.util.Optional.ofNullable(entries.get(path))
        .flatMap(ArchiveEntry::fingerprint)
        .map(digest -> digest.text());
  }
}
