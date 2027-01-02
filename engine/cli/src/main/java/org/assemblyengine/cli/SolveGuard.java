package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.jspecify.annotations.Nullable;

/// The required last change of every guarded result. A guard names the whole ordered review,
/// including the jobs that would have been unguarded on their own.
final class SolveGuard {
  private static final String KIND = "solveGuard";
  private static final String CHANGES = "documentChanges";

  private SolveGuard() {}

  /// A continuing input or a design condition requires the whole review to be checked.
  static boolean required(JsonObject acceptance) {
    return acceptance.members().containsKey("links")
        || acceptance.members().containsKey("publishedValues")
        || acceptance.members().containsKey("proposed")
        || acceptance.members().containsKey("currentInputs")
        || acceptance.members().containsKey("protectionsForNewElement")
        || (acceptance.members().get("ownership") instanceof JsonObject ownership
            && (ownership.members().containsKey("originalBlocks")
                || ownership.members().containsKey(WholeOwnership.KEY)))
        || acceptance.members().containsKey("deferred");
  }

  /// The exact edit before the guard and the fingerprint of the retained evidence, by job.
  record Job(String id, Fingerprint evidence, JsonObject edit) {
    /// Refuse an edit that already carries a guard or has no solved file to offer.
    Job {
      new Fingerprint("sha256:" + id);
      var changes = changes(edit);
      if (changes.isEmpty() || !kind(changes.getFirst()).equals("solvedFile")) {
        throw new IllegalArgumentException("missing solved file for job " + id);
      }
      for (var change : changes) {
        if (kind(change).equals(KIND)) {
          throw new IllegalArgumentException("unexpected solve guard in job " + id);
        }
      }
    }

    /// The row whose canonical bytes bind the job's identity, evidence and exact edit.
    private JsonObject wire() {
      return new JsonObject(
          Map.of(
              "job",
              new JsonString(id),
              "evidence",
              new JsonString(evidence.text()),
              "edit",
              edit));
    }

    /// Appends exactly one guard and preserves the other result fields.
    JsonObject seal(JsonObject result, Fingerprint fingerprint) {
      if (!new JsonString(id).equals(result.members().get("job"))
          || !edit.equals(result.members().get("edit"))) {
        throw new IllegalArgumentException("changed job " + id);
      }
      var changes = new ArrayList<>(changes(edit));
      changes.add(guard(id, fingerprint));
      var members = new LinkedHashMap<>(result.members());
      members.put("edit", new JsonObject(Map.of(CHANGES, new JsonArray(changes))));
      return new JsonObject(members);
    }

    /// Removes just the expected last guard. The constructor also rejects one anywhere earlier.
    static Job read(JsonObject result, Fingerprint evidence, Fingerprint expected) {
      String id = SolveGuard.id(result);
      var changes = changes(object(result.members().get("edit")));
      if (changes.isEmpty() || !guard(id, expected).equals(changes.getLast())) {
        throw new IllegalArgumentException("missing or mismatched solve guard for job " + id);
      }
      var edit =
          new JsonObject(Map.of(CHANGES, new JsonArray(changes.subList(0, changes.size() - 1))));
      return new Job(id, evidence, edit);
    }
  }

  /// Checks the spelling before the id is used in a path.
  static String id(JsonObject result) {
    var value = result.members().get("job");
    if (!(value instanceof JsonString(String text))) {
      throw new IllegalArgumentException("missing job id");
    }
    return new Fingerprint("sha256:" + text).digits();
  }

  /// The same order and membership must be present in the retained evidence of every job.
  static Fingerprint membership(List<String> ids) {
    if (ids.isEmpty() || ids.stream().distinct().count() != ids.size()) {
      throw new IllegalArgumentException("empty review or repeated job");
    }
    return Engine.guardedFingerprint(
        CanonicalJson.write(new JsonArray(ids.stream().<JsonValue>map(JsonString::new).toList())));
  }

  /// Includes every job and its exact edit. An artifact change changes its evidence fingerprint.
  static Fingerprint fingerprint(List<Job> jobs) {
    membership(jobs.stream().map(Job::id).toList());
    return Engine.guardedFingerprint(
        CanonicalJson.write(new JsonArray(jobs.stream().<JsonValue>map(Job::wire).toList())));
  }

  /// A caller's claimed fingerprint is only useful after checking it against the retained review.
  static Fingerprint claimed(JsonObject result) {
    var changes = changes(object(result.members().get("edit")));
    if (changes.isEmpty()
        || !(object(changes.getLast()).members().get("fingerprint") instanceof JsonString value)) {
      throw new IllegalArgumentException("missing solve guard for job " + id(result));
    }
    return new Fingerprint(value.value());
  }

  /// The only guard this job may carry for the given review.
  private static JsonObject guard(String id, Fingerprint fingerprint) {
    return new JsonObject(
        Map.of(
            "kind", new JsonString(KIND),
            "version", new JsonInteger(1),
            "job", new JsonString(id),
            "fingerprint", new JsonString(fingerprint.text())));
  }

  /// Reject a second edit field that would disappear when removing the guard.
  static List<JsonValue> changes(JsonObject edit) {
    if (edit.members().size() != 1 || !(edit.members().get(CHANGES) instanceof JsonArray array)) {
      throw new IllegalArgumentException("invalid solve edit");
    }
    return array.elements();
  }

  /// Requires an explicitly named operation.
  static String kind(JsonValue change) {
    if (!(object(change).members().get("kind") instanceof JsonString kind)) {
      throw new IllegalArgumentException("invalid solve change");
    }
    return kind.value();
  }

  /// Distinguishes a malformed request from an absent operation.
  private static JsonObject object(@Nullable JsonValue value) {
    if (!(value instanceof JsonObject object)) {
      throw new IllegalArgumentException("invalid solve object");
    }
    return object;
  }
}
