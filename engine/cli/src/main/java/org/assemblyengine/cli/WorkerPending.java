package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.jspecify.annotations.Nullable;

/// Answers `ae/job/pending`: what `ae solve --stale` would solve of the retained snapshot, in its
/// order, and what it would refuse with before its first job. It registers no job and writes no
/// file.
final class WorkerPending {
  private static final String SNAPSHOT = "snapshot";

  private WorkerPending() {}

  /// Answers a request, refusing by its parameters and then by the guards of a start, in the order
  /// a start applies them. A file the answer cannot be built from is the client's to hear of, so
  /// only a failure to send is thrown.
  static void answer(
      Path site, ChildChannel channel, JsonObject request, Delivery.Retained retained)
      throws IOException {
    JsonValue params = request.members().get("params");
    if (params != null && !wellFormed(params)) {
      WorkerJobs.error(channel, request, WorkerJobs.INVALID_PARAMS, "Invalid params", Map.of());
      return;
    }
    if (retained.blocked()) {
      WorkerJobs.error(
          channel,
          request,
          WorkerJobs.BLOCKED_REQUEST,
          "Compile stopped",
          Map.of("reason", new JsonString("time_limit")));
      return;
    }

    var current = WorkerCheckpoint.current(retained, named(params));
    Optional<JsonObject> listed;
    try {
      listed = current.isEmpty() ? Optional.empty() : listing(site, current.orElseThrow());
    } catch (IOException _) {
      WorkerJobs.error(
          channel,
          request,
          WorkerJobs.BLOCKED_REQUEST,
          "Listing failed",
          Map.of("reason", new JsonString("io")));
      return;
    }
    if (listed.isEmpty()) {
      WorkerJobs.error(channel, request, WorkerJobs.CONTENT_MODIFIED, "Content modified", Map.of());
      return;
    }
    WorkerJobs.result(channel, request, listed.orElseThrow());
  }

  /// Whether the parameters are an object holding nothing but an optional snapshot name.
  private static boolean wellFormed(JsonValue params) {
    return params instanceof JsonObject object
        && object.members().keySet().stream().allMatch(SNAPSHOT::equals)
        && (!object.members().containsKey(SNAPSHOT)
            || object.members().get(SNAPSHOT) instanceof JsonString);
  }

  /// The snapshot well formed parameters name, if they name one.
  private static @Nullable String named(@Nullable JsonValue params) {
    return params instanceof JsonObject object
            && object.members().get(SNAPSHOT) instanceof JsonString(String snapshot)
        ? snapshot
        : null;
  }

  /// The result for a retained checkpoint; empty when its compile lowered the site, its capture
  /// lacks what a solver reads and nothing the compile found stops a run.
  private static Optional<JsonObject> listing(Path site, WorkerCheckpoint checkpoint)
      throws IOException {
    var read = WorkerSolve.read(checkpoint.contents());
    if (read.isEmpty()) return Optional.empty();
    var binding = read.orElseThrow().binding();
    if (binding.blocking().isEmpty() || binding.metadata().isEmpty()) return Optional.empty();
    var found = binding.blocking().orElseThrow();

    var order =
        StaleSchedule.order(
            found.findings(), binding.facts().elements(), binding.metadata().orElseThrow());
    var capture = read.orElseThrow().capture();
    if (capture.isEmpty() || !found.lowered()) {
      // A client reads the answer of a start as a reason to ask again. Asking again does not help
      // where a finding stops the run or where the compile has no pair of stored files to lower
      // with.
      return found.lowered() && order.refused().isEmpty()
          ? Optional.empty()
          : Optional.of(result(checkpoint, JsonNull.NULL, order.refused(), List.of()));
    }
    return ordered(site, checkpoint, capture.orElseThrow(), found, order);
  }

  /// Puts the pending elements in the order of a run, then asks what a run asks before its first
  /// job.
  private static Optional<JsonObject> ordered(
      Path site,
      WorkerCheckpoint checkpoint,
      WorkerSolve.Capture capture,
      EditorResult.Blocking found,
      StaleSchedule.Order order)
      throws IOException {
    var elements = capture.binding().facts().elements();
    var named = new TreeMap<String, EditorResult.Element>(CodePointOrder.INSTANCE);
    elements.forEach(element -> named.put(element.name(), element));
    var ordered =
        order.elements().stream().map(name -> Objects.requireNonNull(named.get(name))).toList();
    // A run refuses such an element's job for an incomplete capture, as a start does, unless
    // something stops it before its first job.
    if (ordered.stream().anyMatch(element -> WorkerSolve.problem(capture, element).isEmpty())) {
      return order.refused().isEmpty()
          ? Optional.empty()
          : Optional.of(result(checkpoint, JsonNull.NULL, order.refused(), List.of()));
    }

    // The parts are registered only when there is a solver to pick, as a run asks for its listing.
    var listing =
        order.elements().isEmpty()
            ? new StaleSchedule.Listing(List.of(), Set.of())
            : StaleSchedule.Listing.of(WorkerSolve.loadCatalog(capture));
    var refused = order.refused();
    List<StaleSchedule.Alone> alone = List.of();
    if (refused.isEmpty()) {
      var authoring = capture.binding().facts().authoring().orElseThrow();
      Path assembly = JobPaths.captured(site, capture.binding()).assembly();
      var selection =
          StaleSchedule.select(assembly, elements, order.elements(), listing, authoring);
      refused = selection.refused().stream().toList();
      alone = selection.alone();
    }

    var pending =
        ordered.stream()
            .<JsonValue>map(element -> entry(element, listing, found.findings()))
            .toList();
    return Optional.of(result(checkpoint, new JsonArray(pending), refused, alone));
  }

  /// One pending element, its solver when exactly one lists its kind, and the first finding of the
  /// compile that makes it pending.
  private static JsonObject entry(
      EditorResult.Element element, StaleSchedule.Listing listing, List<Finding> findings) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("element", new JsonString(element.name()));
    members.put("kind", new JsonString(element.kind()));
    var matching = listing.matching(element.kind());
    if (matching.size() == 1) {
      members.put("component", new JsonString(matching.getFirst().component()));
      members.put("solver", new JsonString(matching.getFirst().name()));
    }

    var first =
        findings.stream()
            .filter(finding ->
                finding.pending()
                    && finding instanceof Finding.Named pending
                    && pending.name().equals(element.name()))
            .findFirst()
            .orElseThrow();
    members.put("finding", EventJson.finding(first));
    return new JsonObject(members);
  }

  /// The members of an answer about the checkpoint's snapshot.
  private static JsonObject result(
      WorkerCheckpoint checkpoint,
      JsonValue pending,
      List<Finding> refused,
      List<StaleSchedule.Alone> alone) {
    return new JsonObject(
        Map.of(
            SNAPSHOT,
            new JsonString(checkpoint.snapshot()),
            "pending",
            pending,
            "refused",
            EventJson.staleFindings(refused, alone)));
  }
}
