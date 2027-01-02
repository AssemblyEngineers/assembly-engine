package org.assemblyengine.engine.layout;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
  public static final String SHARED_CLAIMS = "shared_claims";
  private static final Set<List<String>> SUPPORTED =
      Set.of(
          List.of(),
          List.of(PUBLISHED_VALUES),
          List.of(SHARED_CLAIMS),
          List.of(PUBLISHED_VALUES, SHARED_CLAIMS));

  /// Existing readers construct a view with no optional features.
  public WorldFormat(Optional<LegacyHistory> history, Map<String, String> paths) {
    this(history, paths, List.of());
  }

  /// Keep the declared translations fixed for the lifetime of the view.
  public WorldFormat {
    designPaths = Map.copyOf(designPaths);
    features = List.copyOf(features);
    if (!SUPPORTED.contains(features)) {
      throw new IllegalArgumentException("Unsupported world features.");
    }
  }

  /// Why a declaration of another format is refused.
  public static final String OTHER_FORMAT = "Expected format 2.";

  /// The inspection text uses this reason for a declaration the reader cannot recognize.
  public static final String OTHER_FEATURES = "Expected an empty list of supported features.";

  private static final Set<String> FIELDS = Set.of("features", "format", "world");
  private static final Set<String> LEGACY_FIELDS =
      Set.of("assembly", "acceptances", "receipts", "manifest", "archive", "plans");
  private static final Pattern PLAN = Pattern.compile("p-[0-9a-f]{16}");
  private static final Pattern MAPPED =
      Pattern.compile("assembly_design(?:_(?:[2-9]|[1-9][0-9]+))?\\.ae");

  /// Accepts canonical bytes for this world and the features supported by this reader.
  public static WorldFormat read(byte[] bytes, String world, String assembly) {
    return Objects.requireNonNull(readAssemblies(bytes, world, List.of(assembly)).get(assembly));
  }

  /// Only the converted assembly inherits the original history and relocated design paths.
  public static Map<String, WorldFormat> readAssemblies(
      byte[] bytes, String world, List<String> assemblies) {
    var fields = declaration(bytes);
    if (!fields.getOrDefault("format", JsonNull.NULL).equals(new JsonInteger(2))) {
      throw new IllegalArgumentException(OTHER_FORMAT);
    }
    if (!new JsonString(world).equals(fields.get("world"))) {
      throw new IllegalArgumentException("The world name differs from world.ae.");
    }
    if (!(fields.get("features") instanceof JsonArray features)
        || !features.elements().stream().allMatch(JsonString.class::isInstance)) {
      throw new IllegalArgumentException(OTHER_FEATURES);
    }
    var required =
        features.elements().stream().map(JsonString.class::cast).map(JsonString::value).toList();
    if (!SUPPORTED.contains(required)) {
      throw new IllegalArgumentException(OTHER_FEATURES);
    }
    var ordinary = new WorldFormat(Optional.empty(), Map.of(), required);
    var formats = new LinkedHashMap<String, WorldFormat>();
    assemblies.forEach(name -> formats.put(name, ordinary));
    if (fields.keySet().equals(FIELDS)) return Map.copyOf(formats);
    if (fields.size() != FIELDS.size() + 1
        || !(fields.get("legacy") instanceof JsonObject legacy)
        || !(legacy.members().get("assembly") instanceof JsonString assembly)
        || (!formats.containsKey(assembly.value()) && !required.contains(SHARED_CLAIMS))) {
      throw new IllegalArgumentException("Unexpected world format fields.");
    }
    ElementScope.of(assembly.value());
    formats.put(assembly.value(), legacy(legacy.members(), required));
    return Map.copyOf(formats);
  }

  /// Preserve all fields other than the feature list, including the original conversion identity.
  public static byte[] withFeatures(byte[] bytes, List<String> features) {
    if (!SUPPORTED.contains(features))
      throw new IllegalArgumentException("Unsupported world features.");
    var fields = new LinkedHashMap<>(declaration(bytes));
    fields.put(
        "features", new JsonArray(features.stream().<JsonValue>map(JsonString::new).toList()));
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// Distinguish a trailing line break from other failures of canonical encoding.
  private static Map<String, JsonValue> declaration(byte[] bytes) {
    if (CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted
        && accepted.value() instanceof JsonObject object) {
      return object.members();
    }
    if (bytes.length > 0 && (bytes[bytes.length - 1] == '\n' || bytes[bytes.length - 1] == '\r')) {
      throw new IllegalArgumentException("Canonical JSON must have no trailing line break.");
    }
    throw new IllegalArgumentException("Expected a canonical JSON object.");
  }

  /// Validate the complete declaration before exposing any history or path translation.
  private static WorldFormat legacy(Map<String, JsonValue> fields, List<String> features) {
    if (!fields.keySet().containsAll(LEGACY_FIELDS)
        || fields.size() != LEGACY_FIELDS.size() + (fields.containsKey("design_paths") ? 1 : 0)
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
