package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import org.assemblyengine.build.fixtures.CanonicalOffer;
import org.assemblyengine.build.fixtures.CanonicalOffer.Companion;
import org.assemblyengine.build.fixtures.CanonicalOffer.Identity;
import org.assemblyengine.build.fixtures.CanonicalOffer.Move;
import org.assemblyengine.build.fixtures.CanonicalOffer.Paths;
import org.assemblyengine.build.fixtures.CanonicalOffer.Solved;
import org.assemblyengine.build.fixtures.CanonicalOffer.Store;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import tools.jackson.databind.JsonNode;

/// Converts a wire result at the host boundary; transport-only result fields never enter identity.
/// It reads an offer of one solved member, as `WireOffer` does.
final class OfferDecoder {
  private OfferDecoder() {}

  static CanonicalOffer decode(Path root, JsonObject result) throws IOException {
    return decode(root, OfferEnvelope.serve(result));
  }

  /// Validates the envelope before interpreting only the job and guarded operations.
  static CanonicalOffer decode(Path root, OfferEnvelope envelope) throws IOException {
    var result = envelope.result();
    if (!envelope.transport().accepts(result)) throw unsupported();
    var edit = result.path("edit");
    if (edit.isNull()) throw unsupported();
    var changes = edit.path("documentChanges");
    // The schema takes several solved files, so reading the first two entries would take an offer
    // of several members for an offer of one and drop the rest.
    if (changes.size() > 2
        || (changes.size() == 2 && !"solverStore".equals(text(changes.get(1), "kind")))) {
      throw unsupported();
    }

    var paths = new Paths(root);
    try {
      var file = changes.get(0);
      var solved =
          new Solved(
              paths.decode(text(file, "designUri")),
              version(file.get("version")),
              text(file, "designFingerprint"),
              nullableText(file, "previousFingerprint"),
              move(paths, file, "solutionFingerprint"));
      var store =
          changes.size() == 1 ? Optional.<Store>empty() : Optional.of(store(paths, changes.get(1)));
      return paths.finish(new Identity(text(result, "job"), solved, store));
    } catch (IllegalArgumentException malformed) {
      throw unsupported();
    }
  }

  /// Reads the schema-checked companion list in wire order for canonical order validation.
  private static Store store(Paths paths, JsonNode store) throws IOException {
    var files = store.get("files");
    var moves = new ArrayList<Companion>(files.size());
    for (var file : files)
      moves.add(new Companion(text(file, "path"), move(paths, file, "fingerprint")));

    return new Store(
        text(store, "directory"),
        text(store, "fingerprint"),
        text(store, "designFingerprint"),
        text(store, "solutionFingerprint"),
        moves);
  }

  private static Move move(Paths paths, JsonNode file, String fingerprint) throws IOException {
    return new Move(
        paths.decode(text(file, "oldUri")),
        paths.decode(text(file, "newUri")),
        text(file, fingerprint));
  }

  private static Long version(JsonNode value) throws IOException {
    if (value.isNull()) return null;
    if (value.isIntegralNumber() && value.canConvertToInt()) return value.longValue();
    throw unsupported();
  }

  static Long version(JsonValue value) throws IOException {
    if (value == JsonNull.NULL) return null;
    if (value instanceof JsonInteger integer) return integer.value();
    throw unsupported();
  }

  private static String nullableText(JsonNode file, String field) {
    var value = file.get(field);
    return value.isNull() ? null : value.stringValue();
  }

  private static String text(JsonNode object, String field) {
    return object.get(field).stringValue();
  }

  private static IOException unsupported() {
    return new IOException("unsupported");
  }
}
