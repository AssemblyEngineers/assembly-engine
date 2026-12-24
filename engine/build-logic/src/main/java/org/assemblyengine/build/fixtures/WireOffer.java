package org.assemblyengine.build.fixtures;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/// The transport-independent job and edit, decoded before retirement or filesystem binding. It
/// models an offer of one solved member, which is what the solver store fixtures make, and refuses
/// an offer of several although the result schema takes it.
final class WireOffer {
  private WireOffer() {}

  /// Reads the offer projection of a validated result envelope, not its transport metadata.
  static CanonicalOffer decode(Path root, JsonNode result) {
    require(
        Set.of("job", "outcome", "files", "report", "edit", "refused")
            .containsAll(result.propertyNames()));
    var paths = new CanonicalOffer.Paths(root);
    var edit = result.path("edit");
    fields(edit, "documentChanges");
    var changes = edit.path("documentChanges");
    require(changes.isArray() && changes.size() >= 1 && changes.size() <= 2);
    var solved = solved(paths, changes.path(0));
    var store =
        changes.size() == 2
            ? Optional.of(store(paths, changes.path(1)))
            : Optional.<CanonicalOffer.Store>empty();
    return paths.finish(new CanonicalOffer.Identity(text(result, "job"), solved, store));
  }

  /// Reads the guarded solved replacement, distinguishing absence from explicit null.
  private static CanonicalOffer.Solved solved(CanonicalOffer.Paths paths, JsonNode op) {
    fields(
        op,
        "kind",
        "designUri",
        "oldUri",
        "newUri",
        "version",
        "designFingerprint",
        "solutionFingerprint",
        "previousFingerprint");
    require("solvedFile".equals(text(op, "kind")));
    var previous = op.path("previousFingerprint");
    return new CanonicalOffer.Solved(
        paths.decode(text(op, "designUri")),
        version(op.path("version")),
        text(op, "designFingerprint"),
        previous.isNull() ? null : text(op, "previousFingerprint"),
        move(paths, op, "solutionFingerprint"));
  }

  /// Checks wire-object uniqueness before URI canonicalization can collapse distinct moves.
  private static CanonicalOffer.Store store(CanonicalOffer.Paths paths, JsonNode op) {
    fields(
        op,
        "kind",
        "directory",
        "fingerprint",
        "solutionFingerprint",
        "designFingerprint",
        "files");
    var files = op.path("files");
    require("solverStore".equals(text(op, "kind")) && files.isArray() && files.size() <= 1024);
    var seen = new HashSet<JsonNode>();
    var moves = new ArrayList<CanonicalOffer.Companion>(files.size());
    for (var file : files) {
      fields(file, "path", "oldUri", "newUri", "fingerprint");
      require(seen.add(file));
      moves.add(new CanonicalOffer.Companion(text(file, "path"), move(paths, file, "fingerprint")));
    }
    return new CanonicalOffer.Store(
        text(op, "directory"),
        text(op, "fingerprint"),
        text(op, "designFingerprint"),
        text(op, "solutionFingerprint"),
        moves);
  }

  private static CanonicalOffer.Move move(
      CanonicalOffer.Paths paths, JsonNode file, String fingerprint) {
    return new CanonicalOffer.Move(
        paths.decode(text(file, "oldUri")),
        paths.decode(text(file, "newUri")),
        text(file, fingerprint));
  }

  static Long version(JsonNode value) {
    if (value.isNull()) return null;
    require(value.isIntegralNumber() && value.canConvertToInt());
    return value.longValue();
  }

  private static String text(JsonNode object, String key) {
    require(object.path(key).isString());
    return object.path(key).stringValue();
  }

  private static void fields(JsonNode object, String... keys) {
    require(object.isObject() && object.propertyNames().equals(Set.of(keys)));
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("unsupported offer");
  }
}
