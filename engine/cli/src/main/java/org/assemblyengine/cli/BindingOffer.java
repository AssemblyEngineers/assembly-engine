package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;

/// A world review's single final binding table. Each job carries its own copy, and the review
/// fingerprint covers all copies, every destination and the prior state of the table.
final class BindingOffer {
  static final String FILE = "bindings.json";
  private static final String KIND = "solutionBindings";
  private final JobPaths jobs;
  private final JsonValue previous;
  private final byte[] contents;

  /// Derive the entire table from the final checked design and staged bytes.
  static BindingOffer of(JobPaths jobs, EditorResult result, List<SolveReview.Entry> entries)
      throws IOException {
    var layout = java.util.Objects.requireNonNull(jobs.layout());
    var table =
        Engine.solutionBindings(layout, result)
            .orElseThrow(
                () -> new IllegalArgumentException("cannot establish solved-file bindings"));
    var prior = previous(jobs);
    for (var entry : entries) {
      if (!prior.fingerprint().equals(entry.evidence().inputs().members().get(KIND))) {
        throw new IllegalArgumentException("changed solution bindings. Solve again.");
      }
    }
    verifyUnchanged(jobs, entries, table, prior.rows());
    return new BindingOffer(jobs, prior.fingerprint(), table);
  }

  /// Only solved files explicitly replaced by the checked review can acquire new evidence.
  private static void verifyUnchanged(
      JobPaths jobs, List<SolveReview.Entry> entries, JsonObject table, JsonObject prior) {
    var destinations = new java.util.LinkedHashSet<JsonValue>();
    for (var entry : entries) {
      for (var change : SolveGuard.changes(entry.job().edit())) {
        if (SolveGuard.kind(change).equals("solvedFile")) {
          destinations.add(((JsonObject) change).members().get("newUri"));
        }
      }
    }
    for (var row : table.members().entrySet()) {
      var destination = WorkerResult.fileUri(jobs.assembly().resolve(row.getKey()));
      if (!destinations.contains(destination)
          && !row.getValue().equals(prior.members().get(row.getKey()))) {
        throw new IllegalArgumentException("Unverified solution bindings for " + row.getKey());
      }
    }
  }

  /// The exact previous fingerprint and its decoded rows, from a single read.
  private record Prior(JsonValue fingerprint, JsonObject rows) {
    static final Prior ABSENT = new Prior(JsonNull.NULL, new JsonObject(Map.of()));
  }

  /// Preserve the original distinction between an absent table and an existing empty object.
  private static Prior previous(JobPaths jobs) throws IOException {
    var layout = java.util.Objects.requireNonNull(jobs.layout());
    var directory = Path.of("bindings");
    var file = Path.of(layout.assembly() + ".json");
    try (var root = StoreDirectory.open(jobs.root());
        var store = root.child(Path.of(jobs.store()))) {
      if (store.entry(directory).isEmpty()) return Prior.ABSENT;
      try (var bindings = store.child(directory)) {
        if (bindings.entry(file).isEmpty()) return Prior.ABSENT;
        var bytes = SolveEvidence.read(bindings, List.of(file.toString()));
        if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(JsonObject table))) {
          throw new IllegalArgumentException("Invalid solution bindings. Solve again.");
        }
        return new Prior(new JsonString(Fingerprint.of(bytes).text()), table);
      }
    }
  }

  /// Freeze the canonical bytes once for all edits and all artifact comparisons.
  BindingOffer(JobPaths jobs, JsonValue previous, JsonObject table) {
    this.jobs = jobs;
    this.previous = previous;
    contents = CanonicalJson.write(table);
  }

  /// A repeat take of a served result may use only the identical retained artifact.
  SolveGuard.Job stage(SolveGuard.Job job) throws IOException {
    try (var directory = CompanionDirectory.openJob(jobs, Path.of(job.id()))) {
      if (directory.entry(Path.of(FILE)).isEmpty()) {
        WorkerResult.writeStaged(directory, Path.of(FILE), ByteBuffer.wrap(contents));
      }
    }
    verifyBytes(job.id());
    var changes = new ArrayList<>(SolveGuard.changes(job.edit()));
    changes.add(change(job.id()));
    return new SolveGuard.Job(
        job.id(),
        job.evidence(),
        new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
  }

  /// Check the actual bytes and all five fields, without following a caller-supplied URI.
  void verify(SolveGuard.Job job) throws IOException {
    var changes = SolveGuard.changes(job.edit());
    if (!change(job.id()).equals(changes.getLast())) {
      throw new IllegalArgumentException(
          "missing or changed solution bindings for job " + job.id());
    }
    verifyBytes(job.id());
  }

  /// The last operation before the guard is checked separately from the ordinary job's edits.
  static JsonObject ordinary(JsonObject edit) {
    var changes = SolveGuard.changes(edit);
    if (!SolveGuard.kind(changes.getLast()).equals(KIND)) return edit;
    return new JsonObject(
        Map.of("documentChanges", new JsonArray(changes.subList(0, changes.size() - 1))));
  }

  /// Compare each member's staged copy with the final projection.
  private void verifyBytes(String id) throws IOException {
    if (!Arrays.equals(contents, SolveEvidence.artifact(jobs, id, List.of(FILE)))) {
      throw new IllegalArgumentException("changed staged solution bindings for job " + id);
    }
  }

  /// Both URIs are derived from pinned paths, independent of the offer supplied at approval.
  private JsonObject change(String id) {
    var layout = java.util.Objects.requireNonNull(jobs.layout());
    return new JsonObject(
        Map.of(
            "kind",
            new JsonString(KIND),
            "oldUri",
            WorkerResult.fileUri(jobs.directory(id).resolve(FILE)),
            "newUri",
            WorkerResult.fileUri(jobs.root().resolve(Engine.solutionBindingsPath(layout))),
            "previousFingerprint",
            previous,
            "fingerprint",
            new JsonString(Fingerprint.of(contents).text())));
  }
}
