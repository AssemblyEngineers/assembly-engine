package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.extension.api.space.Position;

/// Compute destinations solely from the original inventory, including a displaced design.
public final class Projection {
  private final String assembly;
  private final Map<String, String> moves = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, byte[]> generated = new TreeMap<>(CodePointOrder.INSTANCE);
  private final List<String> remove = new ArrayList<>();
  private final List<String> unchanged = new ArrayList<>();
  private final Set<String> directories = new java.util.TreeSet<>(CodePointOrder.INSTANCE);
  private final Map<String, String> designPaths;

  /// Reserve the new assembly header before assigning a visible path to its old namesake.
  public Projection(Headers.Original original, String assembly, List<ArchiveEntry> entries)
      throws IOException {
    this(original, assembly, entries, Map.of());
  }

  /// Reconstruct the recorded projection when checking a converted world's inventory.
  Projection(
      Headers.Original original,
      String assembly,
      List<ArchiveEntry> entries,
      Map<String, String> recorded)
      throws IOException {
    this.assembly = assembly;
    designPaths = designPaths(entries);
    header("world.ae", world(original), recorded);
    header(assembly + "/assembly.ae", assembly(original, assembly), recorded);
    directories.add(assembly);
    directories.add(".ae-world");
    for (ArchiveEntry entry : entries) map(entry);
    for (String path : moves.values()) parents(path);
    for (String path : generated.keySet()) parents(path);
  }

  /// Older inventories seal the exact bytes of the unformatted projection. Only that exact
  /// fingerprint can select those bytes when reconstructing the target from the archive.
  private void header(String path, byte[] source, Map<String, String> recorded) throws IOException {
    if (Fingerprint.of(source).text().equals(recorded.get(path))) {
      generated.put(path, source);
    } else if (Formatter.format(path, source) instanceof Outcome.Done(var canonical)) {
      generated.put(path, canonical.bytes());
    } else {
      throw new IOException("Cannot format generated header: " + path);
    }
  }

  /// Check every spelling, including a directory occupied by an old design's children.
  private static Map<String, String> designPaths(List<ArchiveEntry> entries) {
    var occupied = new LinkedHashSet<String>();
    for (ArchiveEntry entry : entries) occupied.add(ArchiveEntry.fold(entry.path()));
    if (!occupied.contains("assembly.ae")) return Map.of();
    String chosen = "assembly_design.ae";
    for (long suffix = 2; occupied.contains(chosen); suffix++) {
      chosen = "assembly_design_" + suffix + ".ae";
    }
    return Map.of("assembly.ae", chosen);
  }

  /// Files and empty directories move by path. A nonempty directory is represented by its children.
  private void map(ArchiveEntry entry) throws IOException {
    String path = entry.path();
    if (SiteInventory.incidental(path)) {
      unchanged.add(path);
    } else if (path.equals("site.ae") || SiteInventory.transientInput(path)) {
      remove.add(path);
    } else {
      String target = destination(path);
      if (entry.fingerprint().isEmpty()) directories.add(target);
      moves.put(path, target);
    }
  }

  /// Retain logical file paths inside the assembly and original plan directories in history.
  private String destination(String path) throws IOException {
    if (path.equals("ae.lock")) return "world.lock";
    if (under(path, "index")) return ".ae-world/ownership" + path.substring("index".length());
    if (under(path, "receipts")) {
      return ".ae-world/history/entries" + path.substring("receipts".length());
    }
    if (under(path, ".ae/plans")) {
      return ".ae-world/history/legacy/plans" + path.substring(".ae/plans".length());
    }
    if (path.startsWith(".ae/")) {
      String local = path.substring(".ae/".length());
      String part = local.split("/", 2)[0];
      return switch (part) {
        case "components",
            "libraries",
            "manifests",
            "registry",
            "reviews",
            "snapshots",
            "protections.json" ->
            ".ae-world/" + local;
        case "bindings", "format.json", "ownership", "history", "undo.pack", "conversion.json" ->
            throw new IOException("Mixed world evidence: " + path);
        default -> ".ae-world/studio/" + assembly + "/" + local;
      };
    }
    return assembly + "/" + designPaths.getOrDefault(path, path);
  }

  private static boolean under(String path, String name) {
    return path.equals(name) || path.startsWith(name + "/");
  }

  /// A shared source parent stays at its original path while its designs move to the assembly.
  public void retain(List<String> parents) {
    for (String path : parents) {
      directories.add(path);
      unchanged.add(path);
      moves.remove(path);
    }
    unchanged.sort(CodePointOrder.INSTANCE);
  }

  /// A missing parent must never be created implicitly outside the recorded inventory.
  private void parents(String path) {
    int slash = path.lastIndexOf('/');
    while (slash > 0) {
      directories.add(path.substring(0, slash));
      slash = path.lastIndexOf('/', slash - 1);
    }
  }

  /// The legacy language has already checked the component IDs and their order.
  private static byte[] world(Headers.Original original) {
    String uses =
        original.uses().isEmpty()
            ? ""
            : "  uses = "
                + new String(
                    CanonicalJson.write(
                        new JsonArray(
                            original.uses().stream().<JsonValue>map(JsonString::new).toList())),
                    StandardCharsets.UTF_8)
                + "\n";
    return ("world " + original.name() + " {\n  format = 2\n  language = 1\n" + uses + "}\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  /// Keep the original dimension and inclusive coordinates in the sole assembly.
  private static byte[] assembly(Headers.Original original, String name) {
    var box = original.bounds();
    return ("assembly "
            + name
            + " {\n  dimension = \""
            + original.dimension()
            + "\"\n  bounds = {\n    min = "
            + position(box.min())
            + "\n    max = "
            + position(box.max())
            + "\n  }\n}\n")
        .getBytes(StandardCharsets.UTF_8);
  }

  private static String position(Position at) {
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }

  /// The original reader and the archive projection must produce identical legacy declarations.
  public void publishLegacy(
      String world,
      String archive,
      ElementScope scope,
      JsonValue manifest,
      Map<String, JsonValue> owners,
      long receipts,
      long acceptances,
      Map<String, JsonValue> plans) {
    if (manifest != JsonNull.NULL) {
      generate(
          ".ae-world/ownership/scope.json",
          new JsonObject(Map.of("manifest", manifest, "elements", new JsonObject(owners))));
    }
    var legacy = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    legacy.put("assembly", new JsonString(scope.assembly()));
    legacy.put("archive", new JsonString(archive));
    legacy.put("receipts", new JsonInteger(receipts));
    legacy.put("acceptances", new JsonInteger(acceptances));
    legacy.put("manifest", manifest);
    legacy.put("plans", new JsonObject(plans));
    if (!designPaths.isEmpty()) {
      legacy.put(
          "design_paths",
          new JsonObject(
              Map.of(
                  "assembly.ae",
                  new JsonString(Objects.requireNonNull(designPaths.get("assembly.ae"))))));
    }
    generate(
        ".ae-world/format.json",
        new JsonObject(
            Map.of(
                "format",
                new JsonInteger(2),
                "world",
                new JsonString(world),
                "features",
                new JsonArray(List.of()),
                "legacy",
                new JsonObject(legacy))));
  }

  /// Include canonical metadata in the staged projection.
  public void generate(String path, JsonObject value) {
    generated.put(path, CanonicalJson.write(value));
    parents(path);
  }

  /// Logical design paths whose visible names change.
  public Map<String, String> designPaths() {
    return designPaths;
  }

  /// Original paths and their destinations.
  public Map<String, String> moves() {
    return java.util.Collections.unmodifiableMap(moves);
  }

  /// Files produced from the checked inputs.
  public Map<String, byte[]> generated() {
    return java.util.Collections.unmodifiableMap(generated);
  }

  /// Parent directories required by the projected files.
  public List<String> directories() {
    return List.copyOf(directories);
  }

  /// Original paths retired during publication.
  public List<String> remove() {
    return List.copyOf(remove);
  }

  /// Paths that stay in place.
  public List<String> unchanged() {
    return List.copyOf(unchanged);
  }
}
