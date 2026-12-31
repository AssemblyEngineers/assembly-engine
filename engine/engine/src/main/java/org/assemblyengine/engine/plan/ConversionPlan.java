package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.directory.PlanPaths;

/// The normal compiler's in-memory result for checking a conversion against the same capture.
public final class ConversionPlan {
  private final Map<String, JsonValue> cells = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, Fingerprint> evidence = new TreeMap<>(CodePointOrder.INSTANCE);
  private final JsonObject manifest;
  private final JsonObject downgrades;
  private final List<Finding> findings;
  private final Set<Finding> downgraded;
  private long writes;
  private long confirmations;
  private long disowned;

  /// Run the ordinary compiler without opening a publication lock or writing a plan.
  public static Outcome<ConversionPlan> compile(
      Planner planner, DigestPrefix snapshot, DigestPrefix registry) throws EngineIoException {
    return planner.compile(snapshot, registry).map(plan -> new ConversionPlan(plan.files()));
  }

  /// Keep all cell fields and the exact fingerprints of the remaining plan files.
  private ConversionPlan(PlanFiles.Built built) {
    manifest = (JsonObject) parse(Objects.requireNonNull(built.files().get(PlanPaths.MANIFEST)));
    downgrades =
        Optional.ofNullable(built.files().get(PlanPaths.DOWNGRADES))
            .map(bytes -> (JsonObject) parse(bytes))
            .orElseGet(() -> new JsonObject(Map.of()));
    findings = built.findings();
    downgraded = built.downgraded();
    built
        .files()
        .forEach((path, bytes) -> {
          if (path.startsWith("cells/")) {
            var chunk = (JsonArray) parse(bytes);
            cells.put(path, chunk);
            chunk.elements().forEach(cell -> count((JsonObject) cell));
          } else if (!path.equals(PlanPaths.MANIFEST)) {
            evidence.put(path, Fingerprint.of(bytes));
          }
        });
  }

  private static JsonValue parse(byte[] bytes) {
    return ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
  }

  /// A conflict is neither a write nor a confirmation. A clear still writes a block.
  private void count(JsonObject cell) {
    String kind = ((JsonString) Objects.requireNonNull(cell.members().get("kind"))).value();
    if (kind.equals("confirm")) confirmations++;
    if (kind.equals("write") || kind.equals("clear")) {
      writes++;
      if (cell.members().get("owner") == org.assemblyengine.canonical.json.JsonNull.NULL)
        disowned++;
    }
  }

  /// Every cell in the compiled order, including supports, confirmations and conflicts.
  public JsonObject cells() {
    return new JsonObject(cells);
  }

  /// Exact fingerprints of the registry, ordering and other non-cell files.
  public Map<String, Fingerprint> evidence() {
    return Map.copyOf(evidence);
  }

  /// The downgrade file, or an empty object when the plan has no such file.
  public JsonObject downgrades() {
    return downgrades;
  }

  /// Includes the input model, declared roles and releases.
  public JsonObject manifest() {
    return manifest;
  }

  /// Original standing and order of the compile's findings.
  public List<Finding> findings() {
    return findings;
  }

  /// Findings that the design downgraded.
  public Set<Finding> downgraded() {
    return downgraded;
  }

  /// Whether the compile's findings block apply.
  public boolean blocking() {
    return manifest.members().get("blocking") == JsonBoolean.TRUE;
  }

  /// Number of proposed writes including clears.
  public long writes() {
    return writes;
  }

  /// Number of existing cells adopted in place.
  public long confirmations() {
    return confirmations;
  }

  /// Number of writes with no resulting owner.
  public long disowned() {
    return disowned;
  }

  /// Names whose ownership would be released.
  public JsonArray releases() {
    return (JsonArray) manifest.members().getOrDefault("releases", new JsonArray(List.of()));
  }
}
