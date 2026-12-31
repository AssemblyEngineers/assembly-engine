package org.assemblyengine.engine.plan;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.element.DataFingerprints;
import org.jspecify.annotations.Nullable;

/// Derive the assembly's solved-file table from checked declarations, never from file names.
public final class SolutionBindings {
  /// A single declared use of a solved file. Multiple members may share the same bytes.
  private record Consumer(String element, String member) {
    JsonValue pair() {
      return new JsonArray(List.of(new JsonString(element), new JsonString(member)));
    }
  }

  private static final Comparator<Consumer> ORDER =
      Comparator.comparing(Consumer::element, CodePointOrder.INSTANCE)
          .thenComparing(Consumer::member, CodePointOrder.INSTANCE);

  private final ElementScope scope;
  private final Map<String, TreeSet<Consumer>> consumers = new TreeMap<>(CodePointOrder.INSTANCE);

  private SolutionBindings(ElementScope scope) {
    this.scope = scope;
  }

  /// The world-relative table of this assembly's solved-file consumers.
  public static String path(WorldView layout) {
    return ".ae-world/bindings/" + layout.assembly() + ".json";
  }

  /// A compile must hash the very same table entries it checked for freshness.
  record Checked(List<Site.ModelFile> model, Set<String> stale) {
    Checked {
      model = List.copyOf(model);
      stale = Set.copyOf(stale);
    }
  }

  /// Include the table in an editor's input identity, without adding a reserved solved entry.
  static SiteDirectory.Data capture(WorldView layout, SiteDirectory.Data data)
      throws EngineIoException {
    var table = layout.root().resolve(path(layout));
    if (Files.isSymbolicLink(table.getParent())
        || !Files.isRegularFile(table, LinkOption.NOFOLLOW_LINKS)) return data;
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    files.putAll(data.bytes());
    files.put(path(layout), SiteDirectory.read(layout.root(), path(layout)));
    return new SiteDirectory.Data(files, data.solved());
  }

  /// The library's locked fingerprint supplies its identity. Only local solved data needs a row.
  static Checked check(
      @Nullable WorldView layout,
      Site site,
      EditorResult.SolvedBinding binding,
      Map<String, byte[]> data)
      throws EngineIoException {
    return check(layout, site, binding, data, Set.of());
  }

  /// A guarded review projects the rows it would publish only for its proposed files.
  static Checked check(
      @Nullable WorldView layout,
      Site site,
      EditorResult.SolvedBinding binding,
      Map<String, byte[]> data,
      Set<String> proposed) {
    if (layout == null) return new Checked(List.of(), Set.of());
    var projection = new SolutionBindings(layout.scope());
    for (var element : site.extensions()) {
      var kind = SolvedContext.kindOf(binding, element.component(), element.kind());
      for (String member : kind.solved().orElseThrow()) {
        if (element.members().get(member) instanceof Site.MemberValue.DataFileValue(var path)
            && path.startsWith("data/solved/")) {
          projection.add(path, element.name(), member);
        }
      }
    }
    var paths = projection.consumers.keySet();
    var selected = select(data.get(path(layout)), paths);
    var rows = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    selected.ifPresent(table -> rows.putAll(table.members()));
    var stale = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (String path : paths) {
      byte[] bytes = java.util.Objects.requireNonNull(data.get(path));
      var expected = projection.row(path, DataFingerprints.of(bytes));
      if (proposed.contains(path)) rows.put(path, expected);
      if (!expected.equals(rows.get(path))) stale.add(path);
    }
    return new Checked(model(layout, new JsonObject(rows)), stale);
  }

  /// A read-only comparison uses the manifest's visible paths and never needs extension code.
  static Optional<List<Site.ModelFile>> model(WorldView layout, List<String> visible)
      throws EngineIoException {
    String prefix = layout.assembly() + "/";
    var paths =
        visible.stream()
            .filter(path -> path.startsWith(prefix + "data/solved/"))
            .map(path -> path.substring(prefix.length()))
            .toList();
    return read(layout, paths).map(rows -> model(layout, rows));
  }

  /// Include the canonical table only when there are solved files to bind.
  private static List<Site.ModelFile> model(WorldView layout, JsonObject rows) {
    return rows.members().isEmpty()
        ? List.of()
        : List.of(
            new Site.ModelFile(
                path(layout), DataFingerprints.of(CanonicalJson.write(rows)).text()));
  }

  /// The full names of the elements the table binds to each of the solved files. A file is left out
  /// when the table has no row for it or the row cannot be read, since nothing shows its elements.
  ///
  /// @param files the paths of the files, relative to the assembly
  public static Map<String, Set<String>> elements(WorldView layout, List<String> files)
      throws EngineIoException {
    var bound = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    read(layout, files)
        .ifPresent(rows ->
            rows.members()
                .forEach((file, row) -> bound(row).ifPresent(names -> bound.put(file, names))));
    return bound;
  }

  /// The elements of one row, or nothing when any part of the row has another form.
  private static Optional<Set<String>> bound(JsonValue row) {
    if (!(row instanceof JsonObject(var members))
        || !(members.get("bindings") instanceof JsonArray(var pairs))) return Optional.empty();
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (JsonValue pair : pairs) {
      if (!(pair instanceof JsonArray(var parts))
          || parts.size() != 2
          || !(parts.getFirst() instanceof JsonString(var element))) return Optional.empty();
      names.add(element);
    }
    return Optional.of(names);
  }

  /// Read the table once and retain only referenced rows. A missing file supplies no proof.
  private static Optional<JsonObject> read(WorldView layout, java.util.Collection<String> paths)
      throws EngineIoException {
    if (paths.isEmpty()) return Optional.of(new JsonObject(Map.of()));
    var file = layout.root().resolve(path(layout));
    if (Files.isSymbolicLink(file.getParent())) return Optional.empty();
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
      return Optional.of(new JsonObject(Map.of()));
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    return select(SiteDirectory.read(layout.root(), path(layout)), paths);
  }

  /// Use retained bytes for checking and hashing, even if the table changes during compilation.
  private static Optional<JsonObject> select(
      byte @Nullable [] bytes, java.util.Collection<String> paths) {
    if (bytes == null || paths.isEmpty()) return Optional.of(new JsonObject(Map.of()));
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(JsonObject table)))
      return Optional.empty();
    var rows = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (String path : paths) {
      var row = table.members().get(path);
      if (row != null) rows.put(path, row);
    }
    return Optional.of(new JsonObject(rows));
  }

  /// Project the original or world editor capture. Empty means the evidence was incomplete or
  /// inconsistent. An empty object is a complete binding with no assembly-owned solved files.
  public static Optional<JsonObject> project(ElementScope scope, EditorResult result) {
    if (result.bound().isEmpty()
        || result.metadata().isEmpty()
        || result.findings().stream()
            .anyMatch(d -> d.finding().code() == Code.ORPHAN_SOLVED_FILE)) {
      return Optional.empty();
    }
    var bound = result.bound().orElseThrow();
    if (bound.authoring().isEmpty()) return Optional.empty();
    var capture = bound.authoring().orElseThrow();
    var projection = new SolutionBindings(scope);
    for (var element : bound.elements()) {
      var files = capture.files().get(element.name());
      if (files == null) continue;
      if (!projection.add(element, files, result.metadata().orElseThrow())) return Optional.empty();
    }
    return projection.table(capture, bound.inputs());
  }

  /// Follow only declared solved members. A raw reader of the same file is not a solved consumer.
  private boolean add(
      EditorResult.Element element, Map<String, String> files, EditorResult.Metadata metadata) {
    var kinds =
        metadata.kinds().stream()
            .filter(kind ->
                kind.name().equals(element.kind()) && kind.component().equals(element.component()))
            .toList();
    if (kinds.size() != 1 || kinds.getFirst().solved().isEmpty()) return false;
    for (String member : kinds.getFirst().solved().orElseThrow()) {
      var path = files.get(member);
      if (path == null) continue;
      if (!SolvedFiles.reserved(local(path))) return false;
      add(path, element.name(), member);
    }
    return true;
  }

  private void add(String path, String name, String member) {
    consumers
        .computeIfAbsent(path, _ -> new TreeSet<>(ORDER))
        .add(new Consumer(scope.qualify(name), member));
  }

  /// Construct the one canonical row shared by conversion and the freshness check.
  private JsonObject row(String path, Fingerprint fingerprint) {
    var pairs =
        new JsonArray(
            java.util.Objects.requireNonNull(consumers.get(path)).stream()
                .map(Consumer::pair)
                .toList());
    return new JsonObject(Map.of("file", new JsonString(fingerprint.text()), "bindings", pairs));
  }

  /// A visible path has one more leading segment than the member's assembly-local key.
  private String local(String path) {
    String prefix = scope.assembly() + "/data/";
    return path.startsWith(prefix) ? path.substring(scope.assembly().length() + 1) : path;
  }

  /// Require the complete captured inventory, even for immutable library files that have no
  /// assembly table entry. Only the assembly's own solved bytes are recorded in the table.
  private Optional<JsonObject> table(
      EditorResult.AuthoringCapture capture, List<EditorResult.Input> inputs) {
    var inventory = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (var input : inputs) {
      if (!input.kind().equals("data") || !SolvedFiles.reserved(local(input.path()))) continue;
      if (input.digest().isEmpty()
          || inventory.put(input.path(), input.digest().orElseThrow()) != null)
        return Optional.empty();
    }
    if (!inventory.keySet().equals(consumers.keySet())) return Optional.empty();
    var rows = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (var entry : consumers.entrySet()) {
      String path = entry.getKey();
      var source = capture.data().get(path);
      if (source == null) return Optional.empty();
      var fingerprint = DataFingerprints.of(source.bytes());
      if (!fingerprint.digits().equals(inventory.get(path))) return Optional.empty();
      String key = local(path);
      if (!key.startsWith("data/solved/")) continue;
      if (rows.put(key, row(path, fingerprint)) != null) return Optional.empty();
    }
    return Optional.of(new JsonObject(rows));
  }
}
