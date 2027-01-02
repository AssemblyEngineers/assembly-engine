package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.conversion.evidence.Projection;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.render.scene.SceneCache;

/// Undo is allowed only while the complete authoritative tree is the original published target.
final class Undo {
  /// The original inventory must come from the checked pack, never from the current world.
  record Proposal(
      WorldLayout layout,
      List<ArchiveEntry> before,
      List<ArchiveEntry> after,
      JsonObject preview) {}

  private Undo() {}

  /// Check the original file set before constructing inverse paths or staging restoration bytes.
  static Proposal prepare(Path root) throws IOException {
    Path absolute = root.toAbsolutePath();
    if (!absolute.equals(absolute.normalize())
        || !Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Expected an unambiguous world directory.");
    }
    var directory = absolute.toRealPath();
    var features =
        org.assemblyengine.engine.language.OpenedWorld.readAll(directory).getFirst().features();
    if (!features.isEmpty()) {
      throw new org.assemblyengine.engine.layout.WorldView.Invalid(
          ".ae-world/format.json",
          "Cannot undo conversion with "
              + String.join(", ", features)
              + " enabled. Later work in this world depends on these features. "
              + "Run ae world inspect to see the current world.");
    }
    var layout = WorldLayout.open(directory);
    AcceptLock.checkPending(layout.root());
    var inputs = SiteInventory.converted(layout);
    var findings = new Findings();
    var archive = UndoArchive.checked(layout);
    var after = archive.map(UndoArchive.Checked::entries).orElse(List.of());
    if (archive.isEmpty()) findings.refuse(UndoArchive.ARCHIVE, "Missing undo archive.");
    var inventory = ConversionInventory.read(layout);
    if (inventory.isPresent()) {
      for (String folder : inventory.orElseThrow().directories()) {
        if (SiteInventory.designDirectory(folder)) inputs.retained(folder);
      }
    }
    var before = inputs.entries();
    if (inventory.isEmpty()) {
      findings.refuse(Baseline.PATH, "Missing or inconsistent conversion inventory.");
    } else {
      check(layout, inventory.orElseThrow(), before, findings);
    }
    var moves = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    if (archive.isPresent()) {
      var header = Headers.original("site.ae", archive.orElseThrow().header());
      var projection = new Projection(header, layout.assembly(), after);
      projection.moves().forEach((source, destination) -> moves.put(destination, source));
      checkLegacyPaths(layout, after, findings);
      checkDestinations(layout, before, after, findings);
      after = retainAssemblyLock(layout.assembly(), before, after);
    }
    if (!findings.refused()) checkBindings(layout, findings);
    findings.warn(
        ".", "Undo restores original files only. It does not reverse blocks or server policy.");
    var names = findings.refused() ? new JsonObject(Map.of()) : names(layout);
    return new Proposal(
        layout, before, after, preview(layout, before, after, moves, names, findings));
  }

  /// Retained paths must be part of the sealed target, even when the assembly name is managed by
  /// the original client. The archive still supplies all restored bytes.
  private static List<ArchiveEntry> retainAssemblyLock(
      String assembly, List<ArchiveEntry> before, List<ArchiveEntry> original) {
    if (!SiteInventory.hasAssemblyLockPath(assembly, before)) {
      return original;
    }
    var target = new TreeMap<String, ArchiveEntry>(CodePointOrder.INSTANCE);
    for (var entry : original) target.put(entry.path(), entry);
    for (var entry : before) {
      if (entry.path().equals(assembly) || SiteInventory.assemblyLock(assembly, entry)) {
        target.put(entry.path(), entry);
      }
    }
    return List.copyOf(target.values());
  }

  /// Check stationary lock bytes and each destination while the original world is intact.
  private static void checkDestinations(
      WorldLayout layout, List<ArchiveEntry> before, List<ArchiveEntry> after, Findings findings)
      throws IOException {
    for (var entry : after) {
      if ((entry.path().equals(Journal.LOCK) || entry.path().equals(LockedInput.ACCEPT))
          && (!Files.isRegularFile(layout.root().resolve(entry.path()), LinkOption.NOFOLLOW_LINKS)
              || !entry.equals(ArchiveEntry.inspect(layout.root(), entry.path())))) {
        findings.refuse(entry.path(), "The original lock changed.");
      }
      if (!SiteInventory.incidental(entry.path())
          && !(entry.fingerprint().isEmpty() && before.contains(entry))
          && !Files.notExists(layout.root().resolve(entry.path()), LinkOption.NOFOLLOW_LINKS)) {
        findings.refuse(entry.path(), "A legacy destination is occupied.");
      }
    }
  }

  /// Only after the checked archive has proved the original designs, lock, components and data
  /// still match may the ordinary binder independently derive the expected solution table.
  private static void checkBindings(WorldLayout layout, Findings findings) throws IOException {
    var result = new Engine(layout).compileForEditor(EditorInputs.NONE, Map.of());
    var projected = org.assemblyengine.engine.plan.SolutionBindings.project(layout.scope(), result);
    String path = org.assemblyengine.engine.plan.SolutionBindings.path(layout);
    Path file = layout.root().resolve(path);
    if (projected.isEmpty() || projected.orElseThrow().members().isEmpty()) {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
        findings.refuse(path, "Unverified binding table.");
    } else if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        || !java.util.Arrays.equals(
            Files.readAllBytes(file),
            org.assemblyengine.canonical.json.CanonicalJson.write(projected.orElseThrow()))) {
      findings.refuse(path, "Changed solved bindings.");
    }
  }

  /// Reject stray old-client inputs that would change the restored site's meaning.
  private static void checkLegacyPaths(
      WorldLayout layout, List<ArchiveEntry> after, Findings findings) throws IOException {
    Path root = layout.root();
    var original = new java.util.LinkedHashSet<String>();
    for (var entry : after) original.add(entry.path());
    for (String path : List.of("ae.lock", "data", "index", "receipts")) {
      if (!path.equals(layout.assembly())
          && !original.contains(path)
          && !Files.notExists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
        findings.refuse(path, "Competing original input.");
      }
    }
    Path store = root.resolve(".ae");
    if (!Files.notExists(store, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isDirectory(store, LinkOption.NOFOLLOW_LINKS)) {
        findings.refuse(".ae", "Unsafe original store.");
        return;
      }
      checkNewLock(root, original, findings);
      if (!original.contains(LockedInput.ACCEPT)
          && !Files.notExists(root.resolve(LockedInput.ACCEPT), LinkOption.NOFOLLOW_LINKS)) {
        checkNewAcceptLock(root, findings);
      }
      try (var paths = Files.walk(store)) {
        for (Path file : paths.toList()) {
          String path = org.assemblyengine.engine.language.SiteDirectory.relative(root, file);
          if (!SiteInventory.incidental(path))
            findings.refuse(path, "Competing original store input.");
        }
      }
    }
    for (String path : org.assemblyengine.engine.language.SiteDirectory.list(root)) {
      if (!path.startsWith(layout.assembly() + "/") && !path.equals("world.ae")) {
        findings.refuse(path, "Competing original design.");
      }
    }
  }

  /// Only a single empty file is incidental when the original site had no accept lock.
  private static void checkNewAcceptLock(Path root, Findings findings) {
    try {
      var lock = ArchiveEntry.inspect(root, LockedInput.ACCEPT);
      if (lock.fingerprint().isPresent() && lock.size() == 0) return;
    } catch (IOException unsafe) {
      findings.refuse(LockedInput.ACCEPT, "Unsafe legacy accept lock.");
      return;
    }
    findings.refuse(LockedInput.ACCEPT, "Expected an empty legacy accept lock.");
  }

  /// A lock created by a read after conversion must be empty, unaliased and under safe parents.
  private static void checkNewLock(Path root, java.util.Set<String> original, Findings findings) {
    if (original.contains(Journal.LOCK)) return;
    try {
      var inventory = SiteInventory.legacyLock(root);
      if (inventory.isEmpty()) return;
      var lock = inventory.orElseThrow();
      if (lock.fingerprint().isEmpty() || lock.size() != 0) {
        findings.refuse(Journal.LOCK, "Expected an empty legacy index lock.");
      }
    } catch (IOException unsafe) {
      findings.refuse(Journal.LOCK, "Unsafe legacy index lock.");
    }
  }

  /// Include names still held solely by an original plan or owner table.
  private static JsonObject names(WorldLayout layout) throws IOException {
    var names = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    java.util.function.Consumer<String> include =
        name -> names.put(layout.scope().local(name), new JsonString(name));
    var editor = new Engine(layout).compileForEditor(EditorInputs.NONE, Map.of());
    editor
        .bound()
        .ifPresent(bound -> bound.elements().forEach(element -> include.accept(element.name())));
    var history = new ReceiptStore(layout).read();
    if (history instanceof Reading.Accepted<List<StoredReceipt>> receipts
        && IndexReader.whole(layout, receipts.value())
            instanceof Reading.Accepted<IndexView> index) {
      index.value().manifest().elements().keySet().forEach(include);
    }
    for (String id : layout.legacyHistory().orElseThrow().plans().keySet()) {
      if (PlanReader.read(layout, id) instanceof Reading.Accepted<PlanReading.Accepted> plan) {
        plan.value().declared().elements().forEach(include);
        plan.value().releases().names().forEach(include);
      }
    }
    return new JsonObject(names);
  }

  /// A changed file, missing directory or added record must prevent even a file-only undo.
  private static void check(
      WorldLayout layout,
      ConversionInventory inventory,
      List<ArchiveEntry> before,
      Findings findings)
      throws IOException {
    var actual = new TreeMap<String, ArchiveEntry>(CodePointOrder.INSTANCE);
    var expected = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    expected.putAll(inventory.files());
    for (var directory : inventory.directories()) expected.put(directory, "");
    boolean hasAssemblyLockPath = SiteInventory.hasAssemblyLockPath(layout.assembly(), before);
    for (var entry : before) {
      if (entry.path().equals(Baseline.PATH)) continue;
      if (!expected.containsKey(entry.path())
          && ((hasAssemblyLockPath && SiteInventory.assemblyLock(layout.assembly(), entry))
              || SiteInventory.worldLock(entry)
              || SiteInventory.lockParent(entry, before))) {
        continue;
      }
      actual.put(entry.path(), entry);
    }
    var paths = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(expected.keySet());
    paths.addAll(actual.keySet());
    for (String path : paths) {
      var entry = actual.get(path);
      if (entry != null && matches(layout, expected, entry)) continue;
      findings.refuse(path, "Changed since conversion.");
      break;
    }
  }

  /// Only additions can be incidental. Keep them in the full inventory so a changed cache
  /// invalidates confirmation and interrupted undo restores even the derived bytes.
  private static boolean matches(
      WorldLayout layout, Map<String, String> expected, ArchiveEntry entry) throws IOException {
    String path = entry.path();
    String original = expected.get(path);
    if (original != null) {
      return original.equals(entry.fingerprint().map(digest -> digest.text()).orElse(""));
    }
    if (entry.fingerprint().isEmpty()) {
      // Every child is checked separately. No child of jobs qualifies.
      return switch (path) {
        case ".ae-world/jobs",
            ".ae-world/scene",
            ".ae-world/scene/tiles",
            ".ae-world/scene/cells" ->
            true;
        default -> false;
      };
    }
    return SceneCache.valid(layout.root(), path, entry.size(), entry.fingerprint().orElseThrow());
  }

  /// Report each restored, removed and retained path. The archive itself is removed on undo.
  private static JsonObject preview(
      WorldLayout layout,
      List<ArchiveEntry> before,
      List<ArchiveEntry> after,
      Map<String, String> moves,
      JsonObject names,
      Findings findings) {
    var fields = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    fields.put("format", new JsonInteger(2));
    fields.put("operation", new JsonString("undo"));
    fields.put("root", new JsonString(layout.root().toString()));
    fields.put("world", new JsonString(layout.world()));
    fields.put("assembly", new JsonString(layout.assembly()));
    fields.put("dimension", new JsonString(layout.dimension()));
    fields.put("inputs", Conversion.fingerprints(before));
    fields.put("moves", Conversion.moves(moves));
    var unchanged = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    var existing = new java.util.LinkedHashSet<>(before);
    for (var entry : after) {
      if (SiteInventory.incidental(entry.path())
          || (existing.contains(entry)
              && (entry.fingerprint().isEmpty()
                  || SiteInventory.assemblyLock(layout.assembly(), entry))))
        unchanged.add(entry.path());
    }
    fields.put(
        "create",
        Conversion.paths(
            after.stream()
                .map(ArchiveEntry::path)
                .filter(path -> !moves.containsValue(path) && !unchanged.contains(path))
                .toList()));
    fields.put(
        "remove",
        Conversion.paths(
            before.stream()
                .map(ArchiveEntry::path)
                .filter(path -> !moves.containsKey(path) && !unchanged.contains(path))
                .toList()));
    fields.put("unchanged", Conversion.paths(List.copyOf(unchanged)));
    long size =
        before.stream()
            .filter(e -> e.path().equals(UndoArchive.ARCHIVE))
            .mapToLong(ArchiveEntry::size)
            .sum();
    fields.put(
        "archive",
        new JsonObject(
            Map.of("path", new JsonString(UndoArchive.ARCHIVE), "bytes", new JsonInteger(size))));
    fields.put(
        "outputs",
        new JsonObject(
            Map.of(
                "plans",
                new JsonString(".ae/plans"),
                "receipts",
                new JsonString("receipts"),
                "snapshots",
                new JsonString(".ae/snapshots"),
                "reviews",
                new JsonString(".ae/reviews"),
                "solves",
                new JsonString("data/solved"),
                "ownership",
                new JsonString("index"))));
    fields.put("names", names);
    fields.put("plan", new PlanCheck(java.util.Optional.empty()).summary());
    fields.put("warnings", findings.warnings());
    fields.put("refusals", findings.refusals());
    fields.put(
        "undo", new JsonString("Restores the original files only. No server records are removed."));
    fields.put("block_writes", new JsonInteger(0));
    fields.put("server_changes", JsonBoolean.FALSE);
    return new JsonObject(fields);
  }
}
