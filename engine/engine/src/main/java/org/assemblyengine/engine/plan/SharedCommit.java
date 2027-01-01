package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Tree;

/// A durable decision binds both versions of the protections and the exact files of the plan,
/// including metadata outside the short plan ID. Recovery needs no design or extension code.
record SharedCommit(
    String id,
    boolean installing,
    Fingerprint before,
    Fingerprint serverBefore,
    Fingerprint after,
    Optional<Fingerprint> previousProof,
    Fingerprint proof,
    Fingerprint plan) {
  private static final Pattern ID = Pattern.compile("p-[0-9a-f]{16}");

  /// Bind the complete covered file set, including the manifest on a renewal.
  static Fingerprint fingerprint(Map<String, byte[]> files) {
    var entries = new TreeMap<String, JsonValue>();
    files.forEach((path, bytes) -> entries.put(path, new JsonString(Fingerprint.of(bytes).text())));
    return Fingerprint.of(new JsonObject(entries));
  }

  /// The decision is published by renaming a complete, forced file.
  byte[] bytes() {
    var fields =
        new TreeMap<String, JsonValue>(
            Map.of(
                "id", new JsonString(id),
                "installing", installing ? JsonBoolean.TRUE : JsonBoolean.FALSE,
                "before", new JsonString(before.text()),
                "server_before", new JsonString(serverBefore.text()),
                "after", new JsonString(after.text()),
                "proof", new JsonString(proof.text()),
                "plan", new JsonString(plan.text())));
    previousProof.ifPresent(value -> fields.put("proof_before", new JsonString(value.text())));
    var payload = new JsonObject(fields);
    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "payload",
                payload,
                "fingerprint",
                new JsonString(Fingerprint.of(payload).text()))));
  }

  /// Validate the marker before using its ID as a path or its digests to authorize a move.
  static SharedCommit read(byte[] bytes) throws Refusal {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      throw new Refusal(SharedPublication.PENDING, "Invalid shared publication marker.");
    }
    var root = Tree.of(accepted.value(), Cause.INVALID_RECORD, SharedPublication.PENDING);
    try {
      root.object(List.of("payload", "fingerprint"), List.of());
      var payload = root.member("payload");
      payload.object(
          List.of("id", "installing", "before", "server_before", "after", "proof", "plan"),
          List.of("proof_before"));
      if (!Fingerprint.of(payload.value()).equals(digest(root.member("fingerprint")))) {
        throw root.mismatch("has an altered publication decision");
      }
      return new SharedCommit(
          payload.member("id").string(ID, "must be a plan id"),
          payload.member("installing").bool(),
          digest(payload.member("before")),
          digest(payload.member("server_before")),
          digest(payload.member("after")),
          payload.optional("proof_before").map(SharedCommit::digest),
          digest(payload.member("proof")),
          digest(payload.member("plan")));
    } catch (Abort invalid) {
      throw new Refusal(SharedPublication.PENDING, invalid.refusal().reason());
    }
  }

  private static Fingerprint digest(Tree node) {
    return Fingerprint.parse(node.string())
        .orElseThrow(() -> node.mismatch("must be a fingerprint"));
  }
}
