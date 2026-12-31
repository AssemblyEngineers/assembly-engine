package org.assemblyengine.engine.layout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.layout.WorldView.LegacyHistory;
import org.assemblyengine.engine.layout.WorldView.LegacyPlan;
import org.jspecify.annotations.Nullable;

/// Checks the declaration only. The readers of historical evidence verify its contents.
public record WorldFormat(
    Optional<LegacyHistory> legacyHistory, Map<String, String> designPaths, List<String> features) {
  public static final String PUBLISHED_VALUES = "published_values";

  /// Existing readers construct a view with no optional features.
  public WorldFormat(Optional<LegacyHistory> history, Map<String, String> paths) {
    this(history, paths, List.of());
  }

  /// Keep the declared translations fixed for the lifetime of the view.
  public WorldFormat {
    designPaths = Map.copyOf(designPaths);
    features = List.copyOf(features);
    if (!features.isEmpty() && !features.equals(List.of(PUBLISHED_VALUES))) {
      throw new IllegalArgumentException("Unsupported world features.");
    }
  }

  /// Why a declaration of another format is refused.
  public static final String OTHER_FORMAT = "Expected format 2.";

  /// Why a declaration that requires any feature is refused.
  public static final String OTHER_FEATURES = "Unsupported world features.";

  private static final Set<String> FIELDS = Set.of("features", "format", "world");
  private static final Set<String> LEGACY_FIELDS =
      Set.of("assembly", "acceptances", "receipts", "manifest", "archive", "plans");
  private static final Pattern PLAN = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern MAPPED =
      Pattern.compile("assembly_design(?:_(?:[2-9]|[1-9][0-9]+))?\\.ae");

  /// Accepts canonical bytes for this world and the features supported by this reader.
  public static WorldFormat read(byte[] bytes, String world, String assembly) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)) {
      if (bytes.length > 0
          && (bytes[bytes.length - 1] == '\n' || bytes[bytes.length - 1] == '\r')) {
        throw new IllegalArgumentException("Canonical JSON must have no trailing line break.");
      }
      throw new IllegalArgumentException("Expected a canonical JSON object.");
    }
    var fields = object.members();
    if (!fields.getOrDefault("format", JsonNull.NULL).equals(new JsonInteger(2))) {
      throw new IllegalArgumentException(OTHER_FORMAT);
    }
    if (!new JsonString(world).equals(fields.get("world"))) {
      throw new IllegalArgumentException("The world name differs from world.ae.");
    }
    if (!(fields.get("features") instanceof JsonArray features)
        || (!features.elements().isEmpty()
            && !features.elements().equals(List.of(new JsonString(PUBLISHED_VALUES))))) {
      throw new IllegalArgumentException(OTHER_FEATURES);
    }
    var required = features.elements().isEmpty() ? List.<String>of() : List.of(PUBLISHED_VALUES);
    if (fields.keySet().equals(FIELDS)) {
      return new WorldFormat(Optional.empty(), Map.of(), required);
    }
    if (fields.size() != FIELDS.size() + 1
        || !(fields.get("legacy") instanceof JsonObject legacy)) {
      throw new IllegalArgumentException("Unexpected world format fields.");
    }
    return legacy(legacy.members(), assembly, required);
  }

  /// Validate the complete declaration before exposing any history or path translation.
  private static WorldFormat legacy(
      Map<String, JsonValue> fields, String assembly, List<String> features) {
    if (!fields.keySet().containsAll(LEGACY_FIELDS)
        || fields.size() != LEGACY_FIELDS.size() + (fields.containsKey("design_paths") ? 1 : 0)
        || !new JsonString(assembly).equals(fields.get("assembly"))
        || !(fields.get("receipts") instanceof JsonInteger receipts)
        || receipts.value() < 0
        || !(fields.get("acceptances") instanceof JsonInteger acceptances)
        || acceptances.value() < 0
        || !(fields.get("archive") instanceof JsonString archive)
        || Fingerprint.parse(archive.value()).isEmpty()
        || !(fields.get("plans") instanceof JsonObject plans)) {
      throw new IllegalArgumentException("Invalid legacy identity.");
    }
    var fingerprints = new LinkedHashMap<String, LegacyPlan>();
    plans
        .members()
        .forEach((id, digest) -> {
          if (!PLAN.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid legacy plan entry.");
          }
          fingerprints.put(id, new LegacyPlan(optionalDigest(digest)));
        });
    var history =
        new LegacyHistory(
            receipts.value(),
            acceptances.value(),
            optionalDigest(fields.get("manifest")),
            archive.value(),
            fingerprints);
    return new WorldFormat(Optional.of(history), legacyPaths(fields), features);
  }

  /// Only the original design with the header filename can have moved.
  private static Map<String, String> legacyPaths(Map<String, JsonValue> fields) {
    if (!fields.containsKey("design_paths")) return Map.of();
    if (!(fields.get("design_paths") instanceof JsonObject mapping)
        || mapping.members().size() != 1
        || !(mapping.members().get("assembly.ae") instanceof JsonString path)
        || !MAPPED.matcher(path.value()).matches()) {
      throw new IllegalArgumentException("Invalid legacy design mapping.");
    }
    return Map.of("assembly.ae", path.value());
  }

  /// Preserve a null fingerprint as a gap rather than inventing evidence.
  private static Optional<String> optionalDigest(@Nullable JsonValue value) {
    if (value == JsonNull.NULL) return Optional.empty();
    if (value instanceof JsonString text && Fingerprint.parse(text.value()).isPresent()) {
      return Optional.of(text.value());
    }
    throw new IllegalArgumentException("Invalid legacy fingerprint.");
  }
}
