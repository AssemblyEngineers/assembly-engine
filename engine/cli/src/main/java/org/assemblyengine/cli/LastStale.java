package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;

/// A single advisory comparison with the preceding review. No acceptance status is inferred. The
/// record never participates in admission, the solve, or the changes a client can apply.
final class LastStale {
  private static final Path RECORD = Path.of("last-stale.json");
  private static final Path JOBS = Path.of("jobs");
  private static final int MAX_BYTES = 64 * 1024 * 1024;

  private LastStale() {}

  /// The pending list only when the saved site is the previous review's projected site.
  static List<String> read(JobPaths paths, EditorResult.Bound bound) {
    try (var root = StoreDescriptor.root(paths.root());
        var ae = root.directory(Path.of(paths.store()));
        var jobs = ae.directory(JOBS)) {
      var record = object(bytes(jobs, RECORD));
      var ids = names(record, "jobs");
      var pending = names(record, "pending");
      if (ids.isEmpty() || pending.isEmpty()) return List.of();
      if (!projection(paths, root, bound, Map.of(), "").equals(field(record, "projection")))
        return List.of();
      return record.equals(evidence(jobs, ids, pending, field(record, "projection")))
          ? pending
          : List.of();
    } catch (IOException | IllegalArgumentException | IllegalStateException _) {
      return List.of();
    }
  }

  /// Publish only after all results and their common review are retained. Remove the old comparison
  /// on settlement or when a new projection cannot be recorded.
  static Optional<Exception> save(
      JobPaths paths,
      List<Event.StaleSolveFinished.Reviewed> review,
      StaleSolve.Projection projection) {
    var pending = projection.pending();
    var bound = projection.bound();
    try (var root = StoreDirectory.open(paths.root());
        var ae = root.child(Path.of(paths.store()));
        var jobs = ae.child(JOBS)) {
      if (pending.isEmpty() || bound.isEmpty()) {
        jobs.deleteFile(RECORD);
        return Optional.empty();
      }
      try {
        var ids = review.stream().map(job -> WorkerResult.text(job.result(), "job")).toList();
        var bytes = contents(paths, review, ids, pending, bound.orElseThrow());
        replace(jobs, Path.of(ids.getFirst() + ".pending"), bytes);
        return Optional.empty();
      } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
        jobs.deleteFile(RECORD);
        return Optional.of(failure);
      }
    } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
      // A missing or inaccessible advisory file cannot turn a completed review into a refusal.
      return Optional.of(failure);
    }
  }

  /// Use the same pinned job directory for staged store files and retained results.
  private static byte[] contents(
      JobPaths paths,
      List<Event.StaleSolveFinished.Reviewed> review,
      List<String> ids,
      List<String> pending,
      EditorResult.Bound bound)
      throws IOException {
    try (var root = StoreDescriptor.root(paths.root());
        var ae = root.directory(Path.of(paths.store()));
        var jobs = ae.directory(JOBS)) {
      String staged = "";
      if (paths.layout() != null) {
        var table = nested(jobs, Path.of(ids.getFirst(), BindingOffer.FILE));
        staged = Fingerprint.of(table).digits();
      }
      String projected = projection(paths, root, bound, stores(jobs, review), staged);
      return CanonicalJson.write(evidence(jobs, ids, pending, projected));
    }
  }

  /// Publish a whole record with a single rename.
  private static void replace(StoreDirectory jobs, Path scratch, byte[] bytes) throws IOException {
    var slot =
        jobs.channel(
            scratch,
            Set.of(
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS));
    try {
      try (slot) {
        var data = ByteBuffer.wrap(bytes);
        while (data.hasRemaining()) slot.write(data);
      }
      jobs.replace(scratch, RECORD);
    } catch (IOException failure) {
      jobs.deleteFile(scratch);
      throw failure;
    }
  }

  /// Bind the pending list and projected inputs to the exact ordered results. Every job must still
  /// have the same review file, including the complete list of IDs.
  private static JsonObject evidence(
      StoreDescriptor jobs, List<String> ids, List<String> pending, String projected)
      throws IOException {
    var order = strings(ids);
    var expected = CanonicalJson.write(new JsonObject(Map.of("jobs", order)));
    var hashes = new ArrayList<JsonValue>();
    for (String id : ids) {
      if (!id.matches("[0-9a-f]{64}")) throw new IOException("invalid job ID");
      try (var job = jobs.directory(Path.of(id))) {
        var review = bytes(job, Path.of("review.json"));
        if (review.length != expected.length + 1
            || review[expected.length] != '\n'
            || !Arrays.equals(expected, 0, expected.length, review, 0, expected.length))
          throw new IOException("different review");
        var saved = bytes(job, Path.of("result.json"));
        if (saved.length == 0 || saved[saved.length - 1] != '\n')
          throw new IOException("incomplete result");
        var result = object(Arrays.copyOf(saved, saved.length - 1));
        if (!id.equals(field(result, "job")) || !"done".equals(field(result, "outcome")))
          throw new IOException("different result");
        hashes.add(new JsonString(Fingerprint.of(saved).text()));
      }
    }
    var fields = new LinkedHashMap<String, JsonValue>();
    fields.put("jobs", order);
    fields.put("pending", strings(pending));
    fields.put("projection", new JsonString(projected));
    fields.put("results", new JsonArray(hashes));
    var proof = Fingerprint.of(new JsonObject(fields));
    fields.remove("results");
    fields.put("proof", new JsonString(proof.text()));
    return new JsonObject(fields);
  }

  /// Preserve the order of the review and the pending list.
  private static JsonArray strings(List<String> names) {
    return new JsonArray(names.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// Read an ordered list from the record.
  private static List<String> names(JsonObject record, String key) {
    if (!(record.members().get(key) instanceof JsonArray values))
      throw new IllegalArgumentException("missing list");
    var names = new ArrayList<String>();
    for (var value : values.elements()) {
      if (!(value instanceof JsonString name)) throw new IllegalArgumentException("invalid name");
      names.add(name.value());
    }
    return names;
  }

  /// Treat a missing or mistyped string as unusable evidence.
  private static String field(JsonObject record, String key) {
    if (record.members().get(key) instanceof JsonString text) return text.value();
    throw new IllegalArgumentException("missing string");
  }

  /// Require one canonical JSON object.
  private static JsonObject object(byte[] bytes) throws IOException {
    if (CanonicalJson.read(bytes) instanceof ReadResult.Accepted(JsonObject value)) return value;
    throw new IOException("invalid advisory evidence");
  }

  /// The effective design in a proposed compile stands in place of its disk copy. Include all other
  /// inputs, and the ownership manifest that identifies the index's chunk contents.
  private static String projection(
      JobPaths paths,
      StoreDescriptor root,
      EditorResult.Bound bound,
      Map<String, Map<String, byte[]>> stores,
      String stagedBindings)
      throws IOException {
    var inputs = new ArrayList<JsonValue>();
    String table = paths.layout() == null ? "" : Engine.solutionBindingsPath(paths.layout());
    // A first solve has no binding input yet. Insert its projected table in capture order.
    if (!stagedBindings.isEmpty()) {
      inputs.add(strings(List.of("data", table, stagedBindings)));
    }
    for (var input : bound.inputs()) {
      if (input.kind().equals("disk")) continue;
      if (input.path().equals(table) && !stagedBindings.isEmpty()) continue;
      inputs.add(strings(List.of(input.kind(), input.path(), input.digest().orElse(""))));
    }
    inputs.add(
        strings(List.of("index", optional(root, paths.store(), "ownership", "manifest.json"))));
    inputs.add(
        strings(List.of("pending", optional(root, paths.store(), "ownership", "pending.json"))));
    for (String component : bound.registeredLoad().orElseThrow().uses()) {
      var digest =
          SolverStore.fingerprint(
              paths.assembly(), component, stores.getOrDefault(component, Map.of()));
      inputs.add(strings(List.of("store", component, digest)));
    }
    return Fingerprint.of(new JsonArray(inputs)).text();
  }

  /// Distinguish a missing ownership file from a file with empty content.
  private static String optional(StoreDescriptor root, String... path) throws IOException {
    try {
      return Fingerprint.of(
              nested(root, Path.of(path[0], Arrays.copyOfRange(path, 1, path.length))))
          .text();
    } catch (NoSuchFileException missing) {
      // A site without an index has no manifest or pending change.
      if (missing.getFile() == null) throw missing;
      return "";
    }
  }

  /// A later job can replace a file already staged by an earlier job of the same component.
  private static Map<String, Map<String, byte[]>> stores(
      StoreDescriptor jobs, List<Event.StaleSolveFinished.Reviewed> review) throws IOException {
    var stores = new TreeMap<String, Map<String, byte[]>>();
    for (var job : review) {
      var result = job.result();
      var edit = (JsonObject) Objects.requireNonNull(result.members().get("edit"));
      for (var change :
          ((JsonArray) Objects.requireNonNull(edit.members().get("documentChanges"))).elements()) {
        var entry = (JsonObject) change;
        if (!"solverStore".equals(WorkerResult.text(entry, "kind"))) continue;
        String directoryName = WorkerResult.text(entry, "directory");
        String component = directoryName.substring(directoryName.lastIndexOf('/') + 1);
        var files = stores.computeIfAbsent(component, _ -> new TreeMap<>());
        try (var directory = jobs.directory(Path.of(WorkerResult.text(result, "job")));
            var store = directory.directory(Path.of("store"))) {
          for (var file :
              ((JsonArray) Objects.requireNonNull(entry.members().get("files"))).elements()) {
            String path = WorkerResult.text((JsonObject) file, "path");
            files.put(path, nested(store, Path.of(path)));
          }
        }
      }
    }
    return stores;
  }

  /// Open one path component at a time under the held directory.
  private static byte[] nested(StoreDescriptor directory, Path path) throws IOException {
    if (path.getNameCount() == 1) return bytes(directory, path);
    try (var child = directory.directory(path.getName(0))) {
      return nested(child, path.subpath(1, path.getNameCount()));
    }
  }

  /// Descriptor-relative opens reject links at every level, and regularChannel rejects FIFOs.
  private static byte[] bytes(StoreDescriptor directory, Path name) throws IOException {
    try (var file = directory.entry(name);
        var channel = file.regularChannel();
        var stream = Channels.newInputStream(channel)) {
      var bytes = stream.readNBytes(MAX_BYTES + 1);
      if (bytes.length > MAX_BYTES) throw new IOException("oversized advisory evidence");
      return bytes;
    }
  }
}
