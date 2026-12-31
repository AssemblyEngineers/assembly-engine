package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.jspecify.annotations.Nullable;

/// One job's retained proof. The ordered set is fixed before any result can be offered. The
/// versions of open documents belong to the edit at take and can vary between result requests.
record SolveEvidence(
    Fingerprint membership,
    JsonObject metadata,
    JsonObject acceptance,
    JsonObject inputs,
    JsonObject after) {
  private static final String FILE = "evidence.json";
  private static final JsonInteger VERSION = new JsonInteger(1);
  private static final Set<String> FIELDS =
      Set.of("version", "set", "result", "acceptance", "inputs", "after");
  private static final Set<String> RESULT = Set.of("job", "outcome", "files", "report");

  /// Binds the result's report and files independently of the edit projected from the facts.
  static SolveEvidence of(Fingerprint membership, JsonObject result, JsonObject draft) {
    return new SolveEvidence(
        membership,
        metadata(result),
        object(draft.members().get("acceptance")),
        object(draft.members().get("inputs")),
        object(draft.members().get("after")));
  }

  /// An offer must still match this report, the exact artifact listing and the retained set.
  void verify(JsonObject result, Fingerprint set) {
    if (!membership.equals(set) || !metadata.equals(metadata(result))) {
      throw new IllegalArgumentException(
          "changed review for " + WorkerResult.text(acceptance, "element"));
    }
  }

  /// Adds the evidence file to an otherwise complete result in code point order.
  static JsonObject listing(JsonObject result) {
    return listing(result, ".ae/jobs/" + SolveGuard.id(result) + "/");
  }

  /// Use the actual front-selected job directory for the evidence file.
  static JsonObject listing(JsonObject result, String directory) {
    return listing(result, directory, List.of(FILE));
  }

  /// Reserve the world table's name in every member's retained artifact list.
  static JsonObject listing(JsonObject result, JobPaths jobs) {
    var files = jobs.layout() == null ? List.of(FILE) : List.of(FILE, BindingOffer.FILE);
    return listing(result, jobs.relative(SolveGuard.id(result)), files);
  }

  /// Register each artifact once before the proof of the reviewed set is written.
  private static JsonObject listing(JsonObject result, String directory, List<String> names) {
    var members = new LinkedHashMap<>(result.members());
    if (!(members.get("files") instanceof JsonArray files)) {
      throw new IllegalArgumentException("missing files for job " + SolveGuard.id(result));
    }
    var paths = new ArrayList<>(files.elements());
    for (String name : names) {
      var path = new JsonString(directory + name);
      if (!paths.contains(path)) paths.add(path);
    }
    paths.sort(
        Comparator.comparing(value -> ((JsonString) value).value(), CodePointOrder.INSTANCE));
    members.put("files", new JsonArray(paths));
    return new JsonObject(members);
  }

  /// Keeps only completed results, rejecting extra fields or a refusal next to the edit.
  private static JsonObject metadata(JsonObject result) {
    String id = SolveGuard.id(result);
    var members = new LinkedHashMap<>(result.members());
    members.remove("edit");
    var fields = new ArrayList<>(members.keySet());
    if (members.get("refused") == JsonNull.NULL) fields.remove("refused");
    if (!Set.copyOf(fields).equals(RESULT)
        || !new JsonString("done").equals(members.get("outcome"))
        || !(members.get("report") instanceof JsonObject)
        || !(members.get("files") instanceof JsonArray files)
        || !hasEvidence(files, id)) {
      throw new IllegalArgumentException("invalid guarded result for job " + id);
    }
    return new JsonObject(members);
  }

  /// A proof can refer to only one namespace, and every artifact must be in the same job.
  private static boolean hasEvidence(JsonArray files, String id) {
    for (String store : List.of(".ae-world", ".ae")) {
      String prefix = store + "/jobs/" + id + "/";
      if (files.elements().contains(new JsonString(prefix + FILE))) {
        return files.elements().stream()
            .allMatch(value -> value instanceof JsonString path && path.value().startsWith(prefix));
      }
    }
    return false;
  }

  /// The canonical bytes identify both the observations and the conditions that live only until
  /// acceptance. An edited file's complete proposed text is checked against its splices.
  private JsonObject wire() {
    return new JsonObject(
        Map.of(
            "version", VERSION,
            "set", new JsonString(membership.text()),
            "result", metadata,
            "acceptance", acceptance,
            "inputs", inputs,
            "after", after));
  }

  /// Stages the evidence under its registered job's pinned directory, never replacing a file.
  Fingerprint write(JobPaths jobs) throws IOException {
    var id = SolveGuard.id(metadata);
    byte[] bytes = CanonicalJson.write(wire());
    try (var directory = CompanionDirectory.openJob(jobs, Path.of(id))) {
      WorkerResult.writeStaged(directory, Path.of(FILE), ByteBuffer.wrap(bytes));
    }
    return Fingerprint.of(bytes);
  }

  /// Verifies canonical framing, the identity of the job and the complete evidence shape.
  static SolveEvidence read(Path site, String id) throws IOException {
    return read(JobPaths.original(site), id);
  }

  /// Read only from the selected job namespace and require its own evidence path.
  static SolveEvidence read(JobPaths jobs, String id) throws IOException {
    byte[] bytes = artifact(jobs, id, List.of(FILE));
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      throw new IllegalArgumentException("invalid evidence for job " + id);
    }
    var fields = object(accepted.value()).members();
    if (!fields.keySet().equals(FIELDS) || !VERSION.equals(fields.get("version"))) {
      throw new IllegalArgumentException("unknown evidence for job " + id);
    }
    var result = object(fields.get("result"));
    if (!id.equals(SolveGuard.id(result))
        || !result.equals(metadata(result))
        || !(result.members().get("files") instanceof JsonArray files)
        || !files.elements().contains(new JsonString(jobs.relative(id) + FILE))) {
      throw new IllegalArgumentException("wrong evidence for job " + id);
    }
    var proof =
        new SolveEvidence(
            new Fingerprint(WorkerResult.text(object(accepted.value()), "set")),
            result,
            object(fields.get("acceptance")),
            object(fields.get("inputs")),
            object(fields.get("after")));
    if (!proof.wire().equals(accepted.value())) {
      throw new IllegalArgumentException("changed evidence for job " + id);
    }
    return proof;
  }

  /// A changed on-disk proof cannot authorize an old offer.
  Fingerprint fingerprint() {
    return Engine.guardedFingerprint(CanonicalJson.write(wire()));
  }

  /// Opens only direct children of pinned directories. A symbolic link anywhere in the path cannot
  /// redirect a read to a different job or site.
  static byte[] artifact(Path site, String id, List<String> path) throws IOException {
    return artifact(JobPaths.original(site), id, path);
  }

  /// Resolve every artifact from the pinned directory of the selected store.
  static byte[] artifact(JobPaths jobs, String id, List<String> path) throws IOException {
    new Fingerprint("sha256:" + id);
    try (var job = CompanionDirectory.openJob(jobs, Path.of(id))) {
      return read(job, path);
    }
  }

  /// The caller supplies a validated job artifact path, with no untrusted absolute URI.
  static byte[] read(StoreDirectory directory, List<String> parts) throws IOException {
    Path entry = StoreDirectory.name(Path.of(parts.getFirst()));
    if (parts.size() > 1) {
      try (var child = directory.child(entry)) {
        return read(child, parts.subList(1, parts.size()));
      }
    }
    var attributes = directory.attributes(entry);
    if (!attributes.isRegularFile() || attributes.size() > Integer.MAX_VALUE) {
      throw new IOException("expected a regular job artifact " + entry);
    }
    try (var channel =
        directory.channel(entry, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
      var bytes = ByteBuffer.allocate(Math.toIntExact(attributes.size()));
      while (bytes.hasRemaining()) {
        if (channel.read(bytes) <= 0) throw new IOException("truncated job artifact " + entry);
      }
      if (channel.read(ByteBuffer.allocate(1)) != -1) {
        throw new IOException("changed job artifact " + entry);
      }
      return bytes.array();
    }
  }

  /// Missing evidence is a refusal, including when a field is present with the wrong type.
  private static JsonObject object(@Nullable JsonValue value) {
    if (!(value instanceof JsonObject object)) {
      throw new IllegalArgumentException("missing evidence field");
    }
    return object;
  }
}
