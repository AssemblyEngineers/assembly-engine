package org.assemblyengine.engine.plan;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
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
    Fingerprint plan)
    implements SharedDecision {
  private static final Pattern ID = Pattern.compile("p-[0-9a-f]{16}");

  /// Bind the complete covered file set, including the manifest on a renewal.
  static Fingerprint fingerprint(Map<String, byte[]> files) {
    var entries = new TreeMap<String, JsonValue>();
    files.forEach((path, bytes) -> entries.put(path, new JsonString(Fingerprint.of(bytes).text())));
    return Fingerprint.of(new JsonObject(entries));
  }

  /// Bind the plan and proof as well as the protection files.
  @Override
  public JsonObject payload() {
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
    return new JsonObject(fields);
  }

  /// Preserve the original plan marker shape, including older decisions without a prior proof.
  static SharedCommit parse(Tree payload) {
    payload.object(
        List.of("id", "installing", "before", "server_before", "after", "proof", "plan"),
        List.of("proof_before"));
    return new SharedCommit(
        payload.member("id").string(ID, "must be a plan id"),
        payload.member("installing").bool(),
        SharedDecision.digest(payload.member("before")),
        SharedDecision.digest(payload.member("server_before")),
        SharedDecision.digest(payload.member("after")),
        payload.optional("proof_before").map(SharedDecision::digest),
        SharedDecision.digest(payload.member("proof")),
        SharedDecision.digest(payload.member("plan")));
  }
}
