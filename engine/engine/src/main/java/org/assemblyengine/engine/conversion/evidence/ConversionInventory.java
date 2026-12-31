package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.ownership.HistoryReads;

/// The conversion baseline, before any later world changes. Readers compare their own immutable
/// evidence to this list, including absences, without requiring a current design to be unchanged.
public final class ConversionInventory {
  private static final String FORMAT = ".ae-world/format.json";
  private static final String SCOPE = ".ae-world/ownership/scope.json";
  private final Map<String, String> files;
  private final List<String> directories;

  private ConversionInventory(Map<String, String> files, List<String> directories) {
    this.files = Collections.unmodifiableMap(files);
    this.directories = List.copyOf(directories);
  }

  /// World-relative file fingerprints at publication, including the complete undo archive.
  public Map<String, String> files() {
    return files;
  }

  /// All original target directories in code point order, including empty directories.
  public List<String> directories() {
    return directories;
  }

  /// A missing or invalid baseline cannot prove any original gaps. A missing archive disables undo
  /// but leaves the separately recorded baseline available for history checks.
  public static Optional<ConversionInventory> read(WorldView layout) throws EngineIoException {
    var path = layout.root().resolve(Baseline.PATH);
    if (layout.origin().isEmpty() || Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
      return Optional.empty();
    try {
      if (!Files.isDirectory(layout.store(), LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
      var info = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      ArchiveEntry.checkFile(path, info);
      var parsed = parse(layout, HistoryReads.read(path));
      if (parsed.isEmpty()) return Optional.empty();
      var inventory = parsed.orElseThrow();
      if (!inventory.matches(layout)) return Optional.empty();
      var checked = UndoArchive.checked(layout);
      if (checked.isPresent() && !inventory.matchesArchive(layout, checked.orElseThrow())) {
        return Optional.empty();
      }
      return parsed;
    } catch (EngineIoException failure) {
      throw failure;
    } catch (IOException failure) {
      throw new EngineIoException(Baseline.PATH, "Reading the conversion inventory", failure);
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// Validate every path and fingerprint before using the set to interpret a missing record.
  private static Optional<ConversionInventory> parse(WorldView layout, byte[] bytes)
      throws IOException {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)
        || !identity(layout, object)
        || !(object.members().get("files") instanceof JsonObject listed)
        || !(object.members().get("directories") instanceof JsonArray folders)) {
      return Optional.empty();
    }
    var files = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var directories = new ArrayList<String>();
    var entries = new TreeMap<String, ArchiveEntry>(CodePointOrder.INSTANCE);
    for (var entry : listed.members().entrySet()) {
      String path = entry.getKey();
      if (!(entry.getValue() instanceof JsonString text) || path.equals(Baseline.PATH)) {
        return Optional.empty();
      }
      files.put(path, text.value());
      entries.put(path, new ArchiveEntry(path, 0, Optional.of(new Fingerprint(text.value()))));
    }
    for (var value : folders.elements()) {
      if (!(value instanceof JsonString name) || entries.containsKey(name.value())) {
        return Optional.empty();
      }
      String path = name.value();
      if (!directories.isEmpty()
          && CodePointOrder.INSTANCE.compare(directories.getLast(), path) >= 0) {
        return Optional.empty();
      }
      directories.add(path);
      entries.put(path, new ArchiveEntry(path, 0, Optional.empty()));
    }
    ArchiveEntry.validate(List.copyOf(entries.values()));
    return Optional.of(new ConversionInventory(files, directories));
  }

  /// Require the exact format and the world that owns this baseline.
  private static boolean identity(WorldView layout, JsonObject object) {
    return object.members().keySet().equals(Set.of("format", "world", "files", "directories"))
        && new JsonInteger(2).equals(object.members().get("format"))
        && new JsonString(layout.world()).equals(object.members().get("world"));
  }

  /// Only the feature list may differ from the sealed conversion declaration. Validate the current
  /// bytes first so normalization cannot hide an unsupported feature or a changed scope.
  private static String originalFormat(WorldView layout) throws IOException {
    var origin = layout.origin().orElseThrow();
    var file = layout.root().resolve(FORMAT);
    ArchiveEntry.checkFile(
        file, Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    byte[] bytes = HistoryReads.read(file);
    var current = WorldFormat.read(bytes, layout.world(), origin.scope().assembly());
    if (!current.equals(origin.declaration()))
      throw new IllegalArgumentException("Changed declaration.");
    var object = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
    var fields = new TreeMap<>(object.members());
    fields.put("features", new JsonArray(List.of()));
    return Fingerprint.of(new JsonObject(fields)).text();
  }

  /// Match the original declarations independently of any later design or ownership changes.
  private boolean matches(WorldView layout) throws IOException {
    var origin = layout.origin().orElseThrow();
    var history = origin.declaration().legacyHistory().orElseThrow();
    if (!files.containsKey("world.ae")
        || !files.containsKey(origin.scope().assembly() + "/assembly.ae")
        || !history.archive().equals(files.get(UndoArchive.ARCHIVE))
        || !originalFormat(layout).equals(files.get(FORMAT))
        || !history
            .manifest()
            .equals(Optional.ofNullable(files.get(".ae-world/ownership/manifest.json")))
        || history.manifest().isPresent() != files.containsKey(SCOPE)) return false;
    String prefix = ".ae-world/history/legacy/plans/";
    for (var plan : history.plans().entrySet()) {
      String path = prefix + plan.getKey();
      if (!directories.contains(path)
          || !plan.getValue()
              .manifest()
              .equals(Optional.ofNullable(files.get(path + "/manifest.json")))) {
        return false;
      }
    }
    return true;
  }

  /// Reconstruct the authoritative target paths from the checked archive instead of trusting a
  /// rewritten inventory to hide an original gap or replace an original receipt.
  private boolean matchesArchive(WorldView layout, UndoArchive.Checked archive) throws IOException {
    var original = Headers.original("site.ae", archive.header());
    var origin = layout.origin().orElseThrow();
    var target = new Projection(original, origin.scope().assembly(), archive.entries(), files);

    if (!original.name().equals(layout.world())
        || !target.designPaths().equals(origin.declaration().designPaths())) {
      return false;
    }
    var expected = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (var entry : archive.entries()) {
      String path = target.moves().get(entry.path());
      if (path != null && entry.fingerprint().isPresent()) {
        expected.put(path, entry.fingerprint().orElseThrow().text());
      }
    }
    originalEvidence(layout, archive, target);
    target.generated().forEach((path, bytes) -> expected.put(path, Fingerprint.of(bytes).text()));
    expected.put(UndoArchive.ARCHIVE, origin.declaration().legacyHistory().orElseThrow().archive());
    String bindings = ".ae-world/bindings/" + origin.scope().assembly() + ".json";
    // Solution rows are mutable authoring evidence. Undo rebinds the verified original inputs
    // independently. A historical query cannot load extension code to derive those rows.
    var immutable = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    immutable.putAll(files);
    immutable.remove(bindings);
    var folders = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    folders.addAll(target.directories());
    if (files.containsKey(bindings)) folders.add(".ae-world/bindings");
    for (var entry : archive.entries()) {
      if (entry.fingerprint().isEmpty()
          && SiteInventory.designDirectory(entry.path())
          && directories.contains(entry.path())) {
        folders.add(entry.path());
      }
    }
    return immutable.equals(expected) && directories.equals(List.copyOf(folders));
  }

  /// Project sequence boundaries and the complete owner table from the original archived inputs.
  private static void originalEvidence(
      WorldView layout, UndoArchive.Checked archive, Projection target) throws IOException {
    var plans =
        new TreeMap<String, org.assemblyengine.canonical.json.JsonValue>(CodePointOrder.INSTANCE);
    var owners =
        new TreeMap<String, org.assemblyengine.canonical.json.JsonValue>(CodePointOrder.INSTANCE);
    var digests =
        new TreeMap<String, org.assemblyengine.canonical.json.JsonValue>(CodePointOrder.INSTANCE);
    long receipts = 0;
    long acceptances = 0;
    for (var entry : archive.entries()) {
      String path = entry.path();
      entry.fingerprint().ifPresent(hash -> digests.put(path, new JsonString(hash.text())));
      if (path.matches("receipts/r-[0-9]{12}")) receipts = Long.parseLong(path.substring(11));
      if (path.matches("index/accepted/a-[0-9]{12}\\.json")) acceptances++;
    }
    for (var entry : archive.entries()) {
      String path = entry.path();
      if (path.matches("\\.ae/plans/p-[0-9a-f]{16}")) {
        plans.put(
            path.substring(10),
            digests.getOrDefault(
                path + "/manifest.json", org.assemblyengine.canonical.json.JsonNull.NULL));
      }
    }
    var manifest =
        digests.getOrDefault(
            "index/manifest.json", org.assemblyengine.canonical.json.JsonNull.NULL);
    if (manifest != org.assemblyengine.canonical.json.JsonNull.NULL) {
      if (!(CanonicalJson.read(archive.manifest()) instanceof ReadResult.Accepted accepted)
          || !(accepted.value() instanceof JsonObject index)
          || !(index.members().get("elements") instanceof JsonObject elements)) {
        throw new IOException("Invalid original owner table.");
      }
      var scope = layout.origin().orElseThrow().scope();
      elements.members().forEach((name, id) -> owners.put(scope.qualify(name), id));
    }
    target.publishLegacy(
        layout.world(),
        layout.origin().orElseThrow().declaration().legacyHistory().orElseThrow().archive(),
        layout.origin().orElseThrow().scope(),
        manifest,
        owners,
        receipts,
        acceptances,
        plans);
  }
}
