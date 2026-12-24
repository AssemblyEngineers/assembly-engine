package org.assemblyengine.build.fixtures;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Projects the fixture capture, not the live filesystem, into a model offer of one solved member.
public record ModeledOffer(
    String job,
    String design,
    String solved,
    String storeRoot,
    String designBytes,
    String inventory) {
  private static final Path SITE = Path.of("/site");
  private static final ObjectMapper JSON = new ObjectMapper();

  CanonicalOffer decode(JsonNode row, OfferSchemas schemas) {
    var result = wire(row);
    if (!schemas.accepts(result, row.path("standalone").asBoolean()))
      throw new IllegalArgumentException("malformed job result");
    return WireOffer.decode(SITE, result);
  }

  /// Projects the capture onto the wire, without converting a malformed supplied value to a
  /// default.
  public JsonNode wire(JsonNode row) {
    if (row.has("wireOffer")) return row.get("wireOffer").deepCopy();
    var result = JSON.createObjectNode().put("outcome", "done");
    if (row.has("offerJob")) result.set("job", row.get("offerJob"));
    else result.put("job", Path.of(job).getFileName().toString());
    result.putArray("files");
    result.putObject("report").put("summary", "").putArray("stops");
    if (row.path("standalone").asBoolean()) result.putNull("refused");
    if (row.path("absentOffer").asBoolean()) return result;

    var changes = result.putObject("edit").putArray("documentChanges");
    var file =
        changes
            .addObject()
            .put("kind", row.path("unsupported").asBoolean() ? "unknown" : "solvedFile");
    endpoint(file, "oldUri", row, "solvedSource", job + "/solution");
    endpoint(file, "newUri", row, "solvedDestination", solved);
    endpoint(file, "designUri", row, "designUri", design);
    file.set("version", row.path("openBuffer").get("offeredVersion"));
    file.put("designFingerprint", hash(designBytes))
        .put("previousFingerprint", hash(bytes(row, "previous", null)))
        .put("solutionFingerprint", hash(SolverStoreAcceptanceModel.ENVELOPE));
    if (!row.path("noStore").asBoolean()) store(changes.addObject(), row);
    return result;
  }

  /// Only an offer with an identity can enter the host's retirement registry.
  Set<CanonicalOffer.Identity> retirement(JsonNode row, OfferSchemas schemas) {
    if (!row.has("retiredOffer") && !row.path("retired").asBoolean()) return Set.of();
    try {
      return Set.of(
          decode(row.has("retiredOffer") ? row.get("retiredOffer") : row, schemas).identity());
    } catch (IllegalArgumentException unsupported) {
      return Set.of();
    }
  }

  /// Captures the store inventory and the exact staged bytes independently of later disk changes.
  private void store(ObjectNode store, JsonNode row) {
    store
        .put("kind", "solverStore")
        .put("directory", storeRoot.substring(0, storeRoot.length() - 1))
        .put("fingerprint", inventory);
    if (!row.path("storeDesign").isNull())
      store.put("designFingerprint", hash(bytes(row, "storeDesign", designBytes)));
    if (!row.path("storeSolution").isNull())
      store.put(
          "solutionFingerprint",
          hash(bytes(row, "storeSolution", SolverStoreAcceptanceModel.ENVELOPE)));
    if (row.path("omitMoves").asBoolean()) return;
    if (row.has("wireMoves")) {
      store.set("files", row.get("wireMoves").deepCopy());
      return;
    }
    if (!row.path("companions").isArray()) return;

    var files = store.putArray("files");
    for (var item : row.path("companions")) {
      var pair = files.addObject();
      pair.set("path", item.get("path"));
      String name = item.path("path").asString("");
      pair.put("fingerprint", hash(bytes(item, "bytes", null)));
      endpoint(pair, "oldUri", item, "source", job + "/store/" + name);
      endpoint(pair, "newUri", item, "destination", storeRoot + name);
    }
  }

  static Long version(JsonNode value) {
    return value.isMissingNode() ? null : WireOffer.version(value);
  }

  static String bytes(JsonNode row, String field, String fallback) {
    JsonNode value = row.path(field);
    return value.isMissingNode() ? fallback : value.isString() ? value.stringValue() : null;
  }

  static String hash(String bytes) {
    if (bytes == null) return null;
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(bytes.getBytes(StandardCharsets.UTF_8));
      return "sha256:" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }

  private static void endpoint(
      ObjectNode object, String key, JsonNode row, String field, String relative) {
    if (row.has(field)) object.set(key, row.get(field));
    else object.put(key, "file:///site/" + relative);
  }
}
