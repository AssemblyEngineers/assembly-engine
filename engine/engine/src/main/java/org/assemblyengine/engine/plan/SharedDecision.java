package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;

/// Both decisions commit the same pair of protection files. Only a plan publication can authorize a
/// change to the plan directory or its coverage.
sealed interface SharedDecision permits SharedCommit, SharedDecision.Removal {
  /// The exact share record before publication.
  Fingerprint before();

  /// The server list that accompanied the original record.
  Fingerprint serverBefore();

  /// The exact share record to install.
  Fingerprint after();

  /// The operation-specific evidence covered by the marker fingerprint.
  JsonObject payload();

  /// A confirmed removal has no plan or proof sources.
  record Removal(String assembly, Fingerprint before, Fingerprint serverBefore, Fingerprint after)
      implements SharedDecision {
    /// Bind the assembly name alongside both versions of the record.
    @Override
    public JsonObject payload() {
      return new JsonObject(
          Map.of(
              "remove", new JsonString(assembly),
              "before", new JsonString(before.text()),
              "server_before", new JsonString(serverBefore.text()),
              "after", new JsonString(after.text())));
    }
  }

  /// Use the same checked envelope for each operation.
  default byte[] bytes() {
    return envelope(payload());
  }

  /// Cover the entire operation, including its checked inputs and previous fingerprints.
  static byte[] envelope(JsonObject payload) {
    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "payload",
                payload,
                "fingerprint",
                new JsonString(Fingerprint.of(payload).text()))));
  }

  /// Check the envelope and the exact operation shape before authorizing any move.
  static SharedDecision read(byte[] bytes) throws Refusal {
    try {
      var payload = payload(bytes, SharedPublication.PENDING);
      if (!payload.has("remove")) return SharedCommit.parse(payload);
      payload.object(List.of("remove", "before", "server_before", "after"), List.of());
      var name = payload.member("remove");
      return new Removal(
          name.build(() -> ElementScope.of(name.string()).assembly()),
          digest(payload.member("before")),
          digest(payload.member("server_before")),
          digest(payload.member("after")));
    } catch (Abort invalid) {
      throw new Refusal(SharedPublication.PENDING, invalid.refusal().reason());
    }
  }

  /// Verify the canonical envelope before identifying the operation.
  static Tree payload(byte[] bytes, String path) throws Refusal {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      throw new Refusal(path, "Invalid publication marker.");
    }
    var root = Tree.of(accepted.value(), Cause.INVALID_RECORD, path);
    root.object(List.of("payload", "fingerprint"), List.of());
    var payload = root.member("payload");
    if (!Fingerprint.of(payload.value()).equals(digest(root.member("fingerprint")))) {
      throw root.mismatch("has an altered publication decision");
    }
    return payload;
  }

  /// Reject noncanonical fingerprints before testing evidence.
  static Fingerprint digest(Tree node) {
    return Fingerprint.parse(node.string())
        .orElseThrow(() -> node.mismatch("must be a fingerprint"));
  }
}
