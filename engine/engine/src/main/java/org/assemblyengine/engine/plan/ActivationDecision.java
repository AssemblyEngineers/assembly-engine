package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.Name;

/// Only fixed activation targets, canonical companions and history heads can be named.
record ActivationDecision(
    String world,
    String existing,
    String added,
    Fingerprint inputs,
    Fingerprint retained,
    Map<String, Change> changes) {
  static final String FORMAT = ".ae-world/format.json";
  static final String SERVER = ".ae-world/protections.json";
  static final String INDEX = ".ae-world/ownership/";
  static final String HEADS = INDEX + "heads/";
  static final String MANIFEST = INDEX + IndexManifest.NAME;
  static final String SCOPE = INDEX + "scope.json";
  static final String SHARES = ProtectionShareFile.PATH;

  /// A null fingerprint in the envelope means the file must be absent.
  record Change(Optional<Fingerprint> before, Optional<Fingerprint> after) {
    /// Include both states even when one is absent.
    JsonValue json() {
      return new JsonObject(
          Map.of(
              "before",
                  before
                      .<JsonValue>map(print -> new JsonString(print.text()))
                      .orElse(JsonNull.NULL),
              "after",
                  after
                      .<JsonValue>map(print -> new JsonString(print.text()))
                      .orElse(JsonNull.NULL)));
    }

    static Change read(Tree node) {
      node.object(List.of("before", "after"), List.of());
      return new Change(print(node.member("before")), print(node.member("after")));
    }

    private static Optional<Fingerprint> print(Tree node) {
      return node.value().equals(JsonNull.NULL)
          ? Optional.empty()
          : Optional.of(SharedDecision.digest(node));
    }
  }

  /// Validate before deriving any filesystem path from a marker.
  ActivationDecision {
    new Name(world);
    OpenedWorld.checkAssemblyName(existing);
    OpenedWorld.checkAssemblyName(added);
    changes = Map.copyOf(changes);
    if (existing.equals(added)) throw new IllegalArgumentException("Duplicate assembly.");
    validate(changes, added + "/assembly.ae");
  }

  /// Only an imported manifest can have a scope removal. Only the server may be absent or present.
  private static void validate(Map<String, Change> changes, String header) {
    if (!changes.keySet().containsAll(List.of(SHARES, SERVER, FORMAT, header))) {
      throw new IllegalArgumentException("Missing activation target.");
    }
    for (var entry : changes.entrySet()) {
      String path = entry.getKey();
      var change = entry.getValue();
      boolean evidence = evidence(path);
      if ((evidence || path.equals(SCOPE)) && !changes.containsKey(MANIFEST)) {
        throw new IllegalArgumentException("Missing activation manifest.");
      }
      boolean before = path.equals(FORMAT) || path.equals(MANIFEST) || path.equals(SCOPE);
      if ((!evidence && !List.of(SHARES, SERVER, FORMAT, MANIFEST, SCOPE, header).contains(path))
          || (!path.equals(SERVER) && change.before().isPresent() != before)
          || change.after().isPresent() == path.equals(SCOPE)) {
        throw new IllegalArgumentException("Invalid activation target " + path);
      }
    }
  }

  private static boolean evidence(String path) {
    return path.startsWith(INDEX)
        && (Chunk.parseClaims(path.substring(INDEX.length())).isPresent() || head(path));
  }

  /// The first directory of a dimension can also be named heads.
  private static boolean head(String path) {
    return path.matches(HEADS + "[ra]-[0-9]{12}\\.json");
  }

  String header() {
    return added + "/assembly.ae";
  }

  Change change(String path) {
    return Objects.requireNonNull(changes.get(path));
  }

  /// The order is derived from the checked targets, never supplied by the marker.
  List<String> order() {
    var paths = new ArrayList<>(List.of(SHARES, SERVER));
    changes.keySet().stream()
        .filter(path ->
            path.startsWith(INDEX) && !head(path) && !path.equals(MANIFEST) && !path.equals(SCOPE))
        .sorted()
        .forEach(paths::add);
    changes.keySet().stream().filter(ActivationDecision::head).sorted().forEach(paths::add);
    if (changes.containsKey(MANIFEST)) paths.add(MANIFEST);
    if (changes.containsKey(SCOPE)) paths.add(SCOPE);
    paths.add(header());
    paths.add(FORMAT);
    return paths;
  }

  /// Fingerprint the entire decision, including explicit absences.
  byte[] bytes() {
    var files = new TreeMap<String, JsonValue>();
    changes.forEach((path, change) -> files.put(path, change.json()));
    return SharedDecision.envelope(
        new JsonObject(
            Map.of(
                "world",
                new JsonString(world),
                "existing",
                new JsonString(existing),
                "added",
                new JsonString(added),
                "inputs",
                new JsonString(inputs.text()),
                "retained",
                new JsonString(retained.text()),
                "changes",
                new JsonObject(files))));
  }

  /// Reject unknown fields and invalid paths before recovery inspects any target.
  static ActivationDecision read(byte[] bytes) throws Refusal {
    try {
      var payload = SharedDecision.payload(bytes, OpenedWorld.ACTIVATION);
      payload.object(
          List.of("world", "existing", "added", "inputs", "retained", "changes"), List.of());
      var files = new TreeMap<String, Change>();
      payload
          .member("changes")
          .entries()
          .forEach((path, node) -> files.put(path, Change.read(node)));
      return new ActivationDecision(
          payload.member("world").string(), payload.member("existing").string(),
          payload.member("added").string(), SharedDecision.digest(payload.member("inputs")),
          SharedDecision.digest(payload.member("retained")), files);
    } catch (Abort | IllegalArgumentException invalid) {
      throw new Refusal(OpenedWorld.ACTIVATION, "Invalid activation decision.");
    }
  }
}
